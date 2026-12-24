package com.fairdrop.registration;

/** 登记接口和「查自己的登记」返回的状态。 */
public enum RegistrationStatus {
    /** 登记成功：BROKER_CONFIRM 下是 broker 已确认落盘；REDIS_STREAM 下是 Redis 已受理；SYNC_DB 下是这一行已经写进库。 */
    REGISTERED,
    /** 已经登记过（数据库里已有记录；REDIS_STREAM 下是去重位已存在）。 */
    ALREADY_REGISTERED,
    /** 已受理但还不能说成功：确认失败、确认超时，或者还在队列里没落库。 */
    PROCESSING,
    /** 没有登记。 */
    NOT_REGISTERED
}
