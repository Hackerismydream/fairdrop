package com.fairdrop.registration;

import java.util.BitSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/**
 * 两种消费端共用的批量写库：整批一条多行 INSERT，重复的按已存在处理（见 {@link RegistrationMapper#insertIgnoringDuplicates}）。
 *
 * <p>写库失败分两类，处理完全不同：
 * <ul>
 *   <li><b>数据类错误</b>（{@link DataIntegrityViolationException}：完整性约束、数据截断、取值越界）：可能是某几行坏了。
 *       逐条写，把坏行交给调用方送进死信，其余照常写进去；</li>
 *   <li><b>其他所有错误</b>：当成库整体写不进去。连不上、连接池满、超时、死锁、只读（主从切换后新主还没关只读，报 1290）、
 *       磁盘满都在这一类，它们和是哪一行无关。一行都不进死信，退避重试到写进去为止：
 *       间隔从 db-retry-backoff 开始翻倍，封顶 db-retry-max-backoff。这期间消息是 unacked（Stream 是 pending），
 *       开抽前检查是 false。</li>
 * </ul>
 * 逐条写时也一样：某一行遇到非数据类错误，说明库在中途又写不进去了，原地等着重试这一行，不把它判成坏行。
 * 一批里每一行都因为数据类错误失败（两行以上），不像是这几行数据坏了，更像是表结构或代码出了问题（比如加了一个
 * 没有默认值的 NOT NULL 列），同样不进死信，接着等。
 *
 * <p>为什么宁可卡住也不进死信：进死信的登记是 broker 已经确认、用户已经看到「登记成功」的，死信目前只能人工处理；
 * 卡住的消息在库恢复之后会自己写进去。
 *
 * <p>调用方拿到结果之后才 ack：这里返回时，成功的那些行已经提交。调用方不想再等时（应用在关闭、通道已经断了），
 * 让 keepTrying 返回 false，这里抛 {@link Abandoned}，调用方什么都不确认，消息之后会被重新投递。
 */
@Component
public class RegistrationWriter {

    private static final Logger log = LoggerFactory.getLogger(RegistrationWriter.class);
    /** 退避时每隔这么久看一眼 keepTrying，调用方要停时最多等这么久。 */
    private static final long CHECK_INTERVAL_MS = 200;

    private final RegistrationMapper mapper;
    private final RegistrationProperties.Consumer config;

    public RegistrationWriter(RegistrationMapper mapper, RegistrationProperties properties) {
        this.mapper = mapper;
        this.config = properties.consumer();
    }

    /**
     * @param failed    判成坏行的行在入参里的下标（只会因为数据类错误）
     * @param lastError 最后一个坏行的错误类型和信息，只用于日志和死信备注
     */
    public record Outcome(BitSet failed, String lastError) {
        public boolean allSucceeded() {
            return failed.isEmpty();
        }
    }

    /** 调用方不再等了，这一批没有写完。已经写进去的行（逐条写时）留在库里，重新投递时会按重复处理。 */
    public static final class Abandoned extends Exception {
        Abandoned() {
            super("调用方不再等待，放弃写库", null, false, false);
        }
    }

    /**
     * @param keepTrying 退避等待期间反复调用，返回 false 就放弃（抛 {@link Abandoned}）
     */
    public Outcome write(List<Registration> rows, BooleanSupplier keepTrying)
            throws InterruptedException, Abandoned {
        if (rows.isEmpty()) {
            return new Outcome(new BitSet(), null);
        }
        Backoff backoff = new Backoff(keepTrying);
        while (true) {
            RuntimeException error = tryInsert(rows);
            if (error == null) {
                return new Outcome(new BitSet(), null);
            }
            if (!isDataError(error)) {
                backoff.pause("整批 " + rows.size() + " 条", error);
                continue;
            }
            Outcome isolated = isolate(rows, keepTrying);
            if (isolated != null) {
                return isolated;
            }
            backoff.pause("整批 " + rows.size() + " 条（逐条写也每一行都是数据类错误，不像是数据坏了）", error);
        }
    }

    /** 逐条写，找出坏行。每一行都因为数据类错误失败（两行以上）时返回 null，交给调用方接着等。 */
    private Outcome isolate(List<Registration> rows, BooleanSupplier keepTrying)
            throws InterruptedException, Abandoned {
        BitSet failed = new BitSet(rows.size());
        String lastError = null;
        for (int i = 0; i < rows.size(); i++) {
            Backoff backoff = new Backoff(keepTrying);
            while (true) {
                RuntimeException error = tryInsert(List.of(rows.get(i)));
                if (error == null) {
                    break;
                }
                if (isDataError(error)) {
                    failed.set(i);
                    lastError = describe(error);
                    break;
                }
                backoff.pause("逐条写的第 " + (i + 1) + " 条", error);
            }
        }
        if (rows.size() > 1 && failed.cardinality() == rows.size()) {
            return null;
        }
        if (!failed.isEmpty()) {
            log.error("登记逐条写库有 {} 条数据类错误，将送进死信：{}", failed.cardinality(), lastError);
        }
        return new Outcome(failed, lastError);
    }

    /** 任何异常都接住：写库这一步抛出来的错误，只有数据类错误会让某一行进死信，其余都当成库暂时写不进去。 */
    private RuntimeException tryInsert(List<Registration> rows) {
        try {
            mapper.insertIgnoringDuplicates(rows);
            return null;
        } catch (RuntimeException e) {
            return e;
        }
    }

    static boolean isDataError(RuntimeException e) {
        return e instanceof DataIntegrityViolationException;
    }

    private static String describe(RuntimeException e) {
        Throwable cause = e instanceof DataAccessException dae ? dae.getMostSpecificCause() : e;
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    /** 一次退避序列：从 db-retry-backoff 开始翻倍，封顶 db-retry-max-backoff。 */
    private final class Backoff {
        private final BooleanSupplier keepTrying;
        private long nextMs = config.dbRetryBackoff().toMillis();
        private int failures;

        Backoff(BooleanSupplier keepTrying) {
            this.keepTrying = keepTrying;
        }

        void pause(String what, RuntimeException error) throws InterruptedException, Abandoned {
            failures++;
            log.warn("登记{}写库失败（连续第 {} 次），{}ms 后重试，不进死信：{}", what, failures, nextMs, describe(error));
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(nextMs);
            while (true) {
                if (!keepTrying.getAsBoolean()) {
                    throw new Abandoned();
                }
                long leftMs = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime());
                if (leftMs <= 0) {
                    break;
                }
                Thread.sleep(Math.min(leftMs, CHECK_INTERVAL_MS));
            }
            nextMs = Math.min(nextMs * 2, config.dbRetryMaxBackoff().toMillis());
        }
    }
}
