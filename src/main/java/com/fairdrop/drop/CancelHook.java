package com.fairdrop.drop;

/** 取消事务中按顺序调用的扩展点。 */
public interface CancelHook {
    /**
     * 发售行已锁定，传入的是取消前的状态与去掉首尾空白后的原因。抛出 BizException 会回滚所有钩子的写入，
     * 错误码原样返回。实现须加入当前事务，禁止 REQUIRES_NEW、模型调用和外部 HTTP。
     * 需要锁本模块的行时先锁发售行。抽签钩子（顺序 100）已检查取消截止，
     * 后续钩子不能等待其他锁或执行耗时操作，以便在取消余量内提交。
     */
    void onCancelling(CancellingDrop drop);
}
