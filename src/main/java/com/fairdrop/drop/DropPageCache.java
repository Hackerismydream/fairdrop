package com.fairdrop.drop;

import java.util.function.Supplier;

/** 用户页面及登记共享的可见发售快照。发售行由调用方按当前外壳和事务读取。 */
public interface DropPageCache {
    DropView read(Drop current, Supplier<DropView> loader);

    record Published(DropView page) {}

    record Cancelled(long id) {}
}
