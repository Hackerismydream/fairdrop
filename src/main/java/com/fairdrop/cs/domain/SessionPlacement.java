package com.fairdrop.cs.domain;

import java.util.*;

public final class SessionPlacement {
    private SessionPlacement() {}

    public record Candidate(int index, int attached, int capacity, boolean up) {}

    public static OptionalInt select(List<Candidate> slots) {
        return slots.stream()
                .filter(s -> s.up() && s.attached() < s.capacity())
                .min(
                        Comparator.comparingInt(Candidate::attached)
                                .thenComparingInt(Candidate::index))
                .map(s -> OptionalInt.of(s.index()))
                .orElseGet(OptionalInt::empty);
    }
}
