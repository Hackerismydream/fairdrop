package com.fairdrop.cache.application;

import com.fairdrop.cache.domain.PageVersion;
import com.fairdrop.drop.DropView;

import java.util.function.Supplier;

public interface PageStorage {
    DropView read(long id, PageVersion version, Supplier<DropView> loader);

    void change(long id, DropView warm);

    void evictLocal(long id);
}
