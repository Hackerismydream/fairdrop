package com.fairdrop.skin.trendytoy;

import com.fairdrop.skin.FulfillmentMethod;
import org.springframework.stereotype.Component;

/**
 * 潮玩的履约：凭核销码到门店按时段提货。骨架实现，这一批没有调用方。
 */
@Component
public class TrendyToyFulfillmentMethod implements FulfillmentMethod {

    public static final String TYPE = "STORE_PICKUP";

    @Override
    public String skin() {
        return TrendyToySkin.ID;
    }

    @Override
    public String type() {
        return TYPE;
    }
}
