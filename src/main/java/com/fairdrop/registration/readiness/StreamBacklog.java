package com.fairdrop.registration.readiness;

/**
 * 对照组 Stream 的积压。
 *
 * @param length           XLEN（只做参考：确认之后会 XDEL，剩下的基本就是没处理完的）
 * @param pending          已投递、还没 XACK 的条数（XINFO GROUPS 的 pending）
 * @param undelivered      还没投递给消费组的条数（XINFO GROUPS 的 lag），-1 表示 Redis 算不出来
 * @param deadLetterLength 死信 Stream 的长度
 * @param error            查询失败时的原因
 */
public record StreamBacklog(String key, String group, long length, long pending, long undelivered,
                            long deadLetterLength, String error) {

    static StreamBacklog failed(String key, String group, String error) {
        return new StreamBacklog(key, group, -1, -1, -1, -1, error);
    }

    boolean known() {
        return error == null;
    }
}
