package com.fairdrop.skin;

import java.util.List;

/** 同一个桶内的登记共享一份名额，桶名会写进公示文件。潮玩按款式分桶。 */
public interface QuotaBucketing {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    /** 这条登记落在哪个桶，返回桶的标识，在同一场发售内唯一。 */
    String bucketOf(BucketingInput input);

    int quotaOf(List<SkuQuota> skus, String bucketKey);

    record SkuQuota(long skuId, int quota) {}

    /** 分桶需要的登记信息。 */
    record BucketingInput(long dropId, long userId, long skuId) {
    }
}
