package com.fairdrop.draw;

/** 公示日志绑定的不可变部分。后续才产生的种子、名次放在 draw.json 外层。 */
public record DrawCommitment(
        String algorithmVersion,
        long dropId,
        int roundNo,
        String configHash,
        String listHash,
        String exclusionHash,
        int entryCount,
        int excludedCount,
        long originalRound,
        long beaconRound,
        boolean lateCommit,
        String frozenAt,
        String committedAt) {}
