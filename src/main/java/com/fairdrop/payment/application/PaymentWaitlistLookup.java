package com.fairdrop.payment.application;

import com.fairdrop.draw.WaitlistLookup;
import com.fairdrop.payment.domain.*;

import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class PaymentWaitlistLookup implements WaitlistLookup {
    private final BackfillRepository backfill;
    private final PaymentProperties properties;

    public PaymentWaitlistLookup(BackfillRepository backfill, PaymentProperties properties) {
        this.backfill = backfill;
        this.properties = properties;
    }

    public Set<WaitlistKey> lost(Collection<WaitlistKey> keys) {
        var ranks =
                keys.stream()
                        .map(
                                k ->
                                        new BackfillRepository.LostRank(
                                                k.dropId(), k.bucketKey(), k.bucketRank()))
                        .toList();
        return backfill.lost(ranks, properties.lostGrace().toMillis()).stream()
                .map(k -> new WaitlistKey(k.dropId(), k.bucketKey(), k.bucketRank()))
                .collect(Collectors.toSet());
    }
}
