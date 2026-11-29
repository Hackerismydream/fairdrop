package com.fairdrop.drop;

/**
 * 发售的生命周期状态，只由人或流程显式推进。
 * 「未开始 / 登记中 / 已截止」不是状态，是按服务端时钟现算的 {@link DropPhase}。
 */
public enum DropStatus {
    /** 草稿，用户看不到。 */
    DRAFT,
    /** 已发布，按 opensAt / closesAt 自动处于未开始、登记中、已截止。 */
    PUBLISHED,
    /** 已抽签。抽签流程还没实现，现在没有代码把状态改成它。 */
    DRAWN,
    /** 已取消。 */
    CANCELLED
}
