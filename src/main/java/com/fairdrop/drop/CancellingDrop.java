package com.fairdrop.drop;

public record CancellingDrop(long id, String skin, DropStatus status, String reason) {}
