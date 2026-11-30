package com.fairdrop.drop;

/**
 * 发布检查通过后按顺序调用。抛出业务异常可否决发布，发售和之前钩子的写入一起回滚。
 * 钩子必须加入当前事务，另开 REQUIRES_NEW 可能等待外层事务已经持有的发售行锁。
 * 同时操作发售和本模块的数据时，所有入口都须先锁发售行，再锁本模块的行。
 */
public interface PublishHook {
    void onPublishing(PublishingDrop drop);
}
