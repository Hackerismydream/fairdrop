package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.TokenUsage;

public record Usage(
        Integer uncachedInput,
        Integer cacheRead,
        Integer cacheWrite,
        Integer output,
        boolean estimatedInput)
        implements TokenUsage {
    public Usage(Integer uncachedInput, Integer cacheRead, Integer cacheWrite, Integer output) {
        this(uncachedInput, cacheRead, cacheWrite, output, false);
    }

    public Usage {
        for (Integer count : new Integer[] {uncachedInput, cacheRead, cacheWrite, output}) {
            if (count != null && count < 0) throw new IllegalArgumentException("token 数必须非负");
        }
    }

    static Usage from(TokenUsage usage) {
        if (usage == null) return null;
        if (usage instanceof Usage reported) return reported;
        return new Usage(
                usage.uncachedInput(),
                usage.cacheRead(),
                usage.cacheWrite(),
                usage.output(),
                usage.estimatedInput());
    }
}
