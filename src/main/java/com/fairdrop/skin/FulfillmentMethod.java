package com.fairdrop.skin;

/**
 * 扩展点三：中签付款之后怎么履约（核销方式）。
 *
 * <p>这一批只有骨架，没有调用方。「门店分时提货」一章会在这里加上发放核销码、核销、爽约回收等方法。
 *
 * <p>各外壳举例：潮玩是到店提货（门店 × 时段 + 一次性核销码）；演唱会是电子票入场核验；校园是现场签到码。
 */
public interface FulfillmentMethod {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    /** 履约方式标识，比如 STORE_PICKUP、E_TICKET、ONSITE_CHECKIN。 */
    String type();
}
