package com.fairdrop.auth;

/**
 * 登录相关的 Redis key。
 *
 * <p>验证码、试错计数、发送冷却三个 key 用 {手机号} 作 hash tag：Redis Cluster 只对花括号里的部分算 slot，
 * 所以同一手机号的三个 key 落在同一个 slot，Lua 脚本才能同时操作它们。
 */
final class RedisKeys {

    private RedisKeys() {
    }

    /** 验证码，String，TTL = fairdrop.auth.code-ttl。 */
    static String loginCode(String phone) {
        return "login:code:{" + phone + "}";
    }

    /** 当前验证码的试错次数，String 计数器。 */
    static String loginCodeAttempts(String phone) {
        return "login:code-attempts:{" + phone + "}";
    }

    /** 发送冷却标记，SET NX EX 60：存在期间不能再发。 */
    static String loginCodeCooldown(String phone) {
        return "login:code-cooldown:{" + phone + "}";
    }

    /** 登录 token，Hash（id / nickname / role），TTL = fairdrop.auth.token-ttl，每次访问续期。 */
    static String loginToken(String token) {
        return "login:token:" + token;
    }
}
