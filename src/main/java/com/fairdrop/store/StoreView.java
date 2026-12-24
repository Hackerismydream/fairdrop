package com.fairdrop.store;

import java.time.LocalTime;

/** 门店的返回值，用户端和管理端共用。 */
public record StoreView(Long id, String name, Double x, Double y, String address,
                        LocalTime openTime, LocalTime closeTime, Boolean enabled) {

    static StoreView of(Store s) {
        return new StoreView(s.getId(), s.getName(), s.getX(), s.getY(), s.getAddress(),
                s.getOpenTime(), s.getCloseTime(), s.getEnabled());
    }
}
