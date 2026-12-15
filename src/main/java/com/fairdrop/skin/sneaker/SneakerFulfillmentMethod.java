package com.fairdrop.skin.sneaker;

import com.fairdrop.skin.FulfillmentMethod;
import org.springframework.stereotype.Component;

/**
 * 球鞋的履约：凭核销码到门店按时段提货。骨架实现，现在没有调用方。
 */
@Component
public class SneakerFulfillmentMethod implements FulfillmentMethod {

    public static final String TYPE = "STORE_PICKUP";

    @Override
    public String skin() {
        return SneakerSkin.ID;
    }

    @Override
    public String type() {
        return TYPE;
    }
}
