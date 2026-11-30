package com.fairdrop.ai.application;

public interface LlmGuard {
    /** 登记 callKey 并检查准入。在 try-with-resources 中使用返回值，先读取 settled()。 */
    GuardedCall open(CallMeta meta);
}
