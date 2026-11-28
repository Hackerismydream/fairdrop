package com.fairdrop.skin.trendytoy;

import com.fairdrop.skin.QuotaBucketing;
import org.springframework.stereotype.Component;

/**
 * 潮玩的分桶：先按款式分。骨架实现，这一批没有调用方。
 * 登记时选了提货门店之后，改成「款式 × 门店」，热门门店的桶抢光后再从总池调拨。
 */
@Component
public class TrendyToyQuotaBucketing implements QuotaBucketing {

    @Override
    public String skin() {
        return TrendyToySkin.ID;
    }

    @Override
    public String bucketOf(BucketingInput input) {
        return "sku:" + input.skuId();
    }
}
