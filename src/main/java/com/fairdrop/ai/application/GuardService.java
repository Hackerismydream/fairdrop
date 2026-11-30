package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.*;
import java.util.Optional;

@Service
public class GuardService implements LlmGuard {
    private static final Logger log = LoggerFactory.getLogger(GuardService.class);
    private static final int MAX_INSERT_TRIES = 3;
    private final AiProperties config;
    private final FeatureGuards guards;
    private final AiCallRepository calls;
    private final BudgetRepository budgets;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;

    public GuardService(
            AiProperties config,
            FeatureGuards guards,
            AiCallRepository calls,
            BudgetRepository budgets,
            ObjectMapper json,
            Clock clock,
            PlatformTransactionManager transactions) {
        this.config = config;
        this.guards = guards;
        this.calls = calls;
        this.budgets = budgets;
        this.json = json;
        this.clock = clock.withZone(ZoneId.of("Asia/Shanghai"));
        tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public GuardedCall open(CallMeta meta) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            log.warn("网关收到活动事务中的调用，调用方应先提交事务");
        AiCall row = pending(meta);
        Session session = new Session(row);
        try {
            insertInNewTransaction("调用行", row, () -> calls.insert(row));
        } catch (DuplicateKeyException duplicate) {
            AiCall existing = tx.execute(t -> calls.byKey(meta.callKey()));
            LocalDateTime now = LocalDateTime.now(clock);
            LocalDateTime cutoff = now.minus(config.pendingStaleAfter());
            if (existing.status == LlmStatus.PENDING && existing.startedAt.isBefore(cutoff)) {
                long id = existing.id;
                tx.executeWithoutResult(t -> calls.abandon(id, cutoff, now));
                existing = tx.execute(t -> calls.byKey(meta.callKey()));
            }
            session.result = result(existing, true);
            return session;
        }
        try {
            for (AdmissionCheck check : session.checks.chain()) {
                AdmissionCheck.Denial denial = check.check(session.admission);
                if (denial != null) {
                    session.finish(denial.status(), denial.code(), null);
                    session.admission.close();
                    break;
                }
            }
            return session;
        } catch (RuntimeException ex) {
            session.admission.close();
            throw ex;
        }
    }

    private void insertInNewTransaction(String target, AiCall row, Runnable insert) {
        for (int attempt = 1; ; attempt++) {
            try {
                tx.executeWithoutResult(t -> insert.run());
                return;
            } catch (PessimisticLockingFailureException ex) {
                // 1213 已回滚整个插入事务，此时还没有预留预算或发送请求。
                if (attempt >= MAX_INSERT_TRIES
                        || !(ex.getMostSpecificCause() instanceof SQLException sql)
                        || sql.getErrorCode() != 1213) {
                    throw ex;
                }
                log.warn(
                        "MySQL 1213 插入重试 target={} feature={} retry={} callKey={}",
                        target,
                        row.feature,
                        attempt,
                        json.getNodeFactory().textNode(row.callKey));
            }
        }
    }

    private AiCall pending(CallMeta m) {
        AiCall row = new AiCall();
        row.callKey = m.callKey();
        row.feature = m.feature();
        row.refType = m.refType();
        row.refKey = m.refKey();
        row.evalRunId = m.evalRunId();
        row.promptId = m.promptId();
        row.promptVersion = m.promptVersion();
        row.promptSha256 = m.promptSha256();
        row.inputSha256 = m.inputSha256();
        row.provider = config.provider();
        row.model = config.deepseek().model();
        row.startedAt = LocalDateTime.now(clock);
        return row;
    }

    private LlmResult result(AiCall row, boolean reused) {
        try {
            JsonNode output = row.outputSummary == null ? null : json.readTree(row.outputSummary);
            LlmStatus status = row.status == LlmStatus.PENDING ? LlmStatus.IN_FLIGHT : row.status;
            return new LlmResult(
                    status,
                    output,
                    row.id,
                    row.promptVersion,
                    row.attempts,
                    row.latencyMs,
                    row.costMicroYuan,
                    row.errorCode,
                    reused);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("调用记录的 JSON 无效");
        }
    }

    private final class Session implements GuardedCall {
        private final AiCall row;
        private final AiProperties.Feature policy;
        private final FeatureGuards.Checks checks;
        private final AdmissionCheck.Admission admission = new AdmissionCheck.Admission();
        private final Instant expires;
        private AttemptTicket active;
        private AttemptOutcome last;
        private LlmResult result;
        private boolean closed;
        private boolean storageFailed;

        Session(AiCall row) {
            this.row = row;
            policy = config.features().get(row.feature);
            checks = guards.byFeature().get(row.feature);
            expires = clock.instant().plus(policy.deadline());
        }

        @Override
        public Optional<LlmResult> settled() {
            return Optional.ofNullable(result);
        }

        @Override
        public AttemptTicket beginAttempt() {
            return beginAttempt(0);
        }

        @Override
        public AttemptTicket beginAttempt(long reserveMicroYuan) {
            requireIdle();
            long reserve = checks.reserve().reserve(reserveMicroYuan);
            Duration remaining = Duration.between(clock.instant(), expires);
            if (remaining.isNegative() || remaining.isZero())
                return AttemptTicket.denied(LlmStatus.TIMEOUT, "DEADLINE");
            if (!checks.circuit().breaker().begin(admission.permit())) {
                return AttemptTicket.blockedAfter(last);
            }
            LocalDate day = LocalDate.now(clock);
            try {
                // 期限耗尽只撤回额度更新，其他等待者仍能使用已提交的当日预算行。
                insertInNewTransaction("预算行", row, () -> budgets.ensureDay(row.feature, day));
                return tx.execute(
                        t -> {
                            String reason =
                                    budgets.tryReserve(
                                            row.feature,
                                            day,
                                            reserve,
                                            policy.dailyCallCap(),
                                            AiProperties.micros(policy.dailyCostCapYuan()));
                            if (reason != null)
                                return AttemptTicket.denied(LlmStatus.BUDGET_EXCEEDED, reason);
                            Duration timeLeft = Duration.between(clock.instant(), expires);
                            if (timeLeft.isNegative() || timeLeft.isZero()) {
                                t.setRollbackOnly();
                                return AttemptTicket.denied(LlmStatus.TIMEOUT, "DEADLINE");
                            }
                            active =
                                    new AttemptTicket(
                                            true, null, null, day, reserve, timeLeft, null);
                            return active;
                        });
            } catch (RuntimeException failure) {
                storageFailed = true;
                throw failure;
            }
        }

        @Override
        public void endAttempt(AttemptTicket ticket, AttemptOutcome outcome, Usage usage) {
            if (closed || ticket == null || active != ticket)
                throw new IllegalStateException("无效或已结账的请求票据");
            var charge =
                    SettlementRule.settle(
                            outcome, usage, config.prices(), ticket.reservedMicroYuan());
            try {
                tx.executeWithoutResult(
                        t -> {
                            budgets.settle(
                                    row.feature,
                                    ticket.budgetDay(),
                                    ticket.reservedMicroYuan(),
                                    charge.budget());
                            calls.account(row.id, usage, charge);
                        });
            } catch (RuntimeException failure) {
                storageFailed = true;
                throw failure;
            } finally {
                checks.circuit().breaker().onResult(admission.permit(), outcome);
            }
            active = null;
            last = outcome;
        }

        @Override
        public LlmResult finish(LlmStatus status, String errorCode, JsonNode output) {
            requireIdle();
            row.finish(
                    status,
                    errorCode,
                    output == null ? null : output.toString(),
                    LocalDateTime.now(clock));
            result =
                    tx.execute(
                            t -> {
                                calls.finish(row);
                                return result(calls.byId(row.id), false);
                            });
            return result;
        }

        private void requireIdle() {
            if (closed || result != null || active != null || storageFailed)
                throw new IllegalStateException("调用已结束或上一次请求还没有结账");
        }

        @Override
        public void close() {
            if (closed) return;
            try {
                if (result == null && !storageFailed && row.status == LlmStatus.PENDING) {
                    // 拿到票据后异常退出，无法证明请求未发出，保留预算。
                    active = null;
                    finish(LlmStatus.ERROR, "INTERNAL", null);
                }
            } catch (DataAccessException
                    | org.springframework.transaction.TransactionException unavailable) {
                log.warn("调用 {} 收尾失败，等待清理过期记录", row.id);
            } finally {
                admission.close();
                closed = true;
            }
        }
    }
}
