package com.fairdrop.cache.application;

import com.fairdrop.cache.domain.PageVersion;
import com.fairdrop.drop.*;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.function.Supplier;

@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "fairdrop.cache.enabled",
        matchIfMissing = true)
@Service
public class PageCacheService implements DropPageCache {
    private final PageStorage pages;

    public PageCacheService(PageStorage pages) {
        this.pages = pages;
    }

    @Override
    public DropView read(Drop row, Supplier<DropView> loader) {
        return pages.read(
                row.getId(),
                new PageVersion(row.getSkin(), row.getStatus().name(), row.getClosesAt()),
                loader);
    }

    @TransactionalEventListener
    public void published(Published e) {
        pages.change(e.page().id(), e.page());
    }

    @TransactionalEventListener
    public void cancelled(Cancelled e) {
        pages.change(e.id(), null);
    }

    // DrawRunner 在公布事务提交后发送该通知，并在中断后补送。
    @EventListener
    public void drawn(DropChangeNotifier.Drawn e) {
        pages.change(e.dropId(), null);
    }
}
