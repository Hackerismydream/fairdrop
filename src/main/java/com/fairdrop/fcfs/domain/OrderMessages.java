package com.fairdrop.fcfs.domain;

import java.util.concurrent.CompletableFuture;

public interface OrderMessages {
    CompletableFuture<Boolean> publish(Reservation order);

    Integer deadLetters();
}
