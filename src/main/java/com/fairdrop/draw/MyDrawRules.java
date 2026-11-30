package com.fairdrop.draw;

import com.fairdrop.draw.MyDrawQuery.MyDraw;
import com.fairdrop.draw.MyDrawQuery.DrawResult;

final class MyDrawRules {
    private MyDrawRules() {}

    static MyDraw resolve(MyDrawMapper.Row row) {
        if (row.excludedRef() != null) {
            return new MyDraw(
                    row.dropId(),
                    row.status(),
                    "EXCLUDED",
                    row.excludedRef(),
                    null,
                    null,
                    null,
                    new DrawResult("EXCLUDED", null, null, row.reasonCode()));
        }
        if (row.entryRef() == null)
            return new MyDraw(
                    row.dropId(), row.status(), "NOT_ENTERED", null, null, null, null, null);

        var sku =
                DropConfigSnapshot.parse(row.configSnapshot()).skus().stream()
                        .filter(s -> ("sku:" + s.id()).equals(row.bucketKey()))
                        .findFirst()
                        .orElseThrow();
        DrawResult result = null;
        if ("PUBLISHED".equals(row.status())) {
            result =
                    row.won()
                            ? new DrawResult("WON", row.bucketRank(), null, null)
                            : new DrawResult(
                                    "WAITLIST",
                                    row.bucketRank(),
                                    row.bucketRank() - sku.quota(),
                                    null);
        }
        return new MyDraw(
                row.dropId(),
                row.status(),
                "ENTERED",
                row.entryRef(),
                sku.id(),
                sku.name(),
                sku.quota(),
                result);
    }
}
