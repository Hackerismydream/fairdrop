package com.fairdrop.registration;

import java.util.BitSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * 两种消费端共用的批量写库。
 *
 * <ol>
 *   <li>整批一条多行 INSERT，重复的按已存在处理（见 {@link RegistrationMapper#insertIgnoringDuplicates}）；</li>
 *   <li>整批失败就退避重试，最多 db-max-attempts 次，扛住数据库短暂抖动；</li>
 *   <li>还失败就逐条写，把坏的那几条找出来。逐条也失败的交给调用方送进死信，其余照常确认。</li>
 * </ol>
 * 调用方拿到结果之后才 ack：这里返回时，成功的那些行已经提交。
 */
@Component
public class RegistrationWriter {

    private static final Logger log = LoggerFactory.getLogger(RegistrationWriter.class);

    private final RegistrationMapper mapper;
    private final RegistrationProperties.Consumer config;

    public RegistrationWriter(RegistrationMapper mapper, RegistrationProperties properties) {
        this.mapper = mapper;
        this.config = properties.consumer();
    }

    /**
     * @param failed    写库失败的行在入参里的下标
     * @param lastError 最后一个错误的类型和信息，只用于日志和死信备注
     */
    public record Outcome(BitSet failed, String lastError) {
        public boolean allSucceeded() {
            return failed.isEmpty();
        }
    }

    public Outcome write(List<Registration> rows) throws InterruptedException {
        if (rows.isEmpty()) {
            return new Outcome(new BitSet(), null);
        }
        DataAccessException last = null;
        long backoff = config.dbRetryBackoff().toMillis();
        for (int attempt = 1; attempt <= config.dbMaxAttempts(); attempt++) {
            try {
                mapper.insertIgnoringDuplicates(rows);
                return new Outcome(new BitSet(), null);
            } catch (DataAccessException e) {
                last = e;
                log.warn("登记整批写库失败（第 {}/{} 次，{} 条）：{}", attempt, config.dbMaxAttempts(), rows.size(),
                        e.getMostSpecificCause().toString());
                if (attempt < config.dbMaxAttempts()) {
                    Thread.sleep(backoff);
                    backoff *= 2;
                }
            }
        }
        // 整批一直失败：逐条写，找出是哪几条坏了
        BitSet failed = new BitSet(rows.size());
        String lastError = describe(last);
        for (int i = 0; i < rows.size(); i++) {
            try {
                mapper.insertIgnoringDuplicates(List.of(rows.get(i)));
            } catch (DataAccessException e) {
                failed.set(i);
                lastError = describe(e);
            }
        }
        if (!failed.isEmpty()) {
            log.error("登记逐条写库仍有 {} 条失败，将送进死信：{}", failed.cardinality(), lastError);
        }
        return new Outcome(failed, lastError);
    }

    private static String describe(DataAccessException e) {
        return e == null ? null : e.getMostSpecificCause().getClass().getSimpleName() + ": "
                + e.getMostSpecificCause().getMessage();
    }
}
