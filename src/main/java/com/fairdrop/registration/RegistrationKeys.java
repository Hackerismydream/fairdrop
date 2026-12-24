package com.fairdrop.registration;

/**
 * 登记用的 Redis key。同一场发售的 key 用 {dropId} 作 hash tag，Redis Cluster 下落在同一个 slot，
 * register.lua 才能在一个脚本里同时读窗口、写去重位、记首次受理、设重发冷却。
 *
 * <p>例外是对照组 REDIS_STREAM 的 Stream：它是全局一个 key（fairdrop.registration.stream.key），
 * 和每场发售的 key 不在同一个 slot。原版黑马点评的秒杀脚本也是这样写的，只能在单机 Redis 上跑。
 * 正式方案 BROKER_CONFIRM 的脚本只碰同一场发售的 key，没有这个限制。
 */
public final class RegistrationKeys {

    private RegistrationKeys() {
    }

    /** 登记窗口，Hash：opensAtMs、closesAtMs（epoch 毫秒）。由 {@link RegistrationGate#warm} 预热。 */
    public static String window(long dropId) {
        return "reg:{" + dropId + "}:window";
    }

    /** 一人一签去重位，BitMap，偏移量是用户 id。 */
    public static String bitmap(long dropId) {
        return "reg:{" + dropId + "}:bitmap";
    }

    /** 首次受理记录，Hash：field 是用户 id，值是「款式 id:受理时间毫秒」。和去重位在同一个脚本里写。 */
    public static String firstAccept(long dropId) {
        return "reg:{" + dropId + "}:first";
    }

    /**
     * 一个用户的重发冷却，String，过期时间等于 confirm-timeout。新登记时设上；去重位已存在时 SET NX 抢到了才重发。
     * 冷却期内同一个人最多发一条消息。
     */
    public static String resendCooldown(long dropId, long userId) {
        return "reg:{" + dropId + "}:resend:" + userId;
    }
}
