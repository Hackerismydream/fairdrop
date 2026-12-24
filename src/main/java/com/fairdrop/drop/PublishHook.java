package com.fairdrop.drop;

/** 发布事务中按顺序调用的扩展点。 */
public interface PublishHook {
    /**
     * 在 AdminDropService.publish 的事务里调用：草稿条件更新成 PUBLISHED、checkPublishable 通过以后，
     * 事务提交之前。提交以后才预热登记窗口（现状）。
     * 抛 BizException 就回滚整个发布，错误码原样回给前端。
     * 不能调模型、不能发外部 HTTP（第四节）。
     * 必须加入发布事务，不能 REQUIRES_NEW：新事务改 fd_drop 或锁发售行，会等外层持有的锁到超时。
     * 要锁自己的表时，发售行在前、自己的行在后；别的事务同时锁两者也照这个顺序，免得和发布事务成环。
     */
    void onPublishing(PublishingDrop drop);
}
