package com.fairdrop.skin;

/**
 * 扩展点二：名额怎么分桶（分桶维度）。
 *
 * <p>同一个桶里的登记一起抽签、共享名额。这一批还没有调用方：
 * 「可复算抽签」一章按桶独立抽签，「先到先得」一章按桶扣库存，届时才会用到，接口也可能随之调整。
 *
 * <p>各外壳的维度举例：潮玩按款式（之后加上提货门店，变成「款式 × 门店」）；
 * 演唱会按「场次 × 票档」；校园按院系配额。
 */
public interface QuotaBucketing {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    /** 这条登记落在哪个桶，返回桶的标识，在同一场发售内唯一。 */
    String bucketOf(BucketingInput input);

    /** 分桶需要的登记信息。 */
    record BucketingInput(long dropId, long userId, long skuId) {
    }
}
