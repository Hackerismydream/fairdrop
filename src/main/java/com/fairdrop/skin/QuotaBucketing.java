package com.fairdrop.skin;

import com.fairdrop.draw.DropConfigSnapshot;

/** 同一个桶内的登记共享一份名额，桶名会写进公示文件。 */
public interface QuotaBucketing {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    /** 这条登记落在哪个桶，返回桶的标识，在同一场发售内唯一。 */
    String bucketOf(BucketingInput input);

    int quotaOf(DropConfigSnapshot snapshot, String bucketKey);

    /** 分桶需要的登记信息。 */
    record BucketingInput(long dropId, long userId, long skuId) {
    }
}
