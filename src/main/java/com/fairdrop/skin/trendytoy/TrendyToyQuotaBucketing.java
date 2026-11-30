package com.fairdrop.skin.trendytoy;

import com.fairdrop.draw.DropConfigSnapshot;
import com.fairdrop.skin.QuotaBucketing;
import org.springframework.stereotype.Component;

/** 潮玩按款式分桶，名额取发布快照。 */
@Component
public class TrendyToyQuotaBucketing implements QuotaBucketing {

    @Override
    public String skin() {
        return TrendyToySkin.ID;
    }

    @Override
    public int quotaOf(DropConfigSnapshot snapshot, String bucketKey) {
        return snapshot.skus().stream().filter(s -> ("sku:" + s.id()).equals(bucketKey))
                .findFirst().orElseThrow(() -> new IllegalStateException("冻结名单的桶没有发布名额")).quota();
    }

    @Override
    public String bucketOf(BucketingInput input) {
        return "sku:" + input.skuId();
    }
}
