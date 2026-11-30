package com.fairdrop.draw;

import java.util.function.Consumer;

public interface EntrySource {
    record Registration(long userId, long skuId) {}

    void read(long dropId, Consumer<Registration> consumer);
}
