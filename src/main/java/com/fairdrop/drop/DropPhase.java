package com.fairdrop.drop;

/** 登记阶段，由发售状态和服务端当前时间算出来，不落库。 */
public enum DropPhase {
    /** 已发布，还没到开放时间。 */
    UPCOMING,
    /** 登记中：opensAt <= now < closesAt。 */
    OPEN,
    /** 已过截止时间，或已抽签。 */
    CLOSED,
    /** 草稿或已取消。 */
    UNAVAILABLE
}
