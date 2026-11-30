package com.fairdrop.moderation.infrastructure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Profile("bench")
@Component
record BenchExtraCopies(int count) {
    BenchExtraCopies(@Value("${fairdrop.moderation.bench.extra-copies:0}") int count) {
        this.count = count;
    }
}
