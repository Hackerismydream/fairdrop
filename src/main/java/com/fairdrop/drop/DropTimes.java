package com.fairdrop.drop;

import java.time.LocalDateTime;
public record DropTimes(long id, LocalDateTime opensAt, LocalDateTime closesAt, LocalDateTime drawAt) {}
