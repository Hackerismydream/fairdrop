package com.fairdrop.skin.sneaker;

import com.fairdrop.skin.QuotaBucketing;
import java.util.List;
import org.springframework.stereotype.Component;

/** 球鞋只按鞋码分桶，名额取发布快照。 */
@Component
public class SneakerQuotaBucketing implements QuotaBucketing {

    @Override
    public String skin() {
        return SneakerSkin.ID;
    }

    @Override
    public int quotaOf(List<SkuQuota> skus, String bucketKey) {
        return skus.stream().filter(s -> ("sku:" + s.skuId()).equals(bucketKey))
                .findFirst().orElseThrow(() -> new IllegalStateException("冻结名单的桶没有发布名额")).quota();
    }

    @Override
    public String bucketOf(BucketingInput input) {
        return "sku:" + input.skuId();
    }
}
