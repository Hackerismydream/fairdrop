package com.fairdrop.ai.domain;

/** 各桶互斥，null 表示供应商没有报告这个桶。 */
public interface TokenUsage {
    Integer uncachedInput();

    Integer cacheRead();

    Integer cacheWrite();

    Integer output();

    default boolean estimatedInput() {
        return false;
    }

    default boolean reported() {
        return uncachedInput() != null
                || cacheRead() != null
                || cacheWrite() != null
                || output() != null;
    }
}
