package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.AttemptOutcome;
import com.fairdrop.ai.domain.LlmStatus;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Optional;

/** 一次逻辑调用由一个调用线程独占。允许的票据只能结账一次。 */
public interface GuardedCall extends AutoCloseable {
    /** open 已拒绝、并发同键或已有终态时带有结果，此时直接返回。 */
    Optional<LlmResult> settled();

    AttemptTicket beginAttempt();

    /** 按这次请求的估价提高预留额；金额单位为微元。 */
    AttemptTicket beginAttempt(long reserveMicroYuan);

    /** 每张已发送的票据结算一次。usage 为空时，2xx 请求按票据上的预留额估价。 */
    void endAttempt(AttemptTicket ticket, AttemptOutcome outcome, Usage usage);

    /** 持久化整次调用的终态。结构化调用只传通过校验的输出，客服传 null。 */
    LlmResult finish(LlmStatus status, String errorCode, JsonNode output);

    /** 半开探测只允许一次 HTTP 请求，调用方据此结束重试或再问。 */
    boolean singleAttempt();

    @Override
    void close();
}
