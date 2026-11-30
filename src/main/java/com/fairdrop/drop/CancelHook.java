package com.fairdrop.drop;

/** 在取消事务内按顺序执行，发售行已锁定。禁止另开事务或调用外部服务。 在抽签检查（顺序 100）之后不能等待其他锁或执行耗时操作，以便在取消余量内提交。 */
public interface CancelHook {
    void onCancelling(CancellingDrop drop);
}
