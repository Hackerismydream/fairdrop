package com.fairdrop.draw;

import com.fairdrop.drop.DropQueryService;
import com.fairdrop.registration.MyRegistrationDrawLookup;

import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class MyDrawQuery implements MyRegistrationDrawLookup {
    private final DropQueryService drops;
    private final MyDrawMapper mapper;

    MyDrawQuery(DropQueryService drops, MyDrawMapper mapper) {
        this.drops = drops;
        this.mapper = mapper;
    }

    public record DrawResult(String outcome, Integer bucketRank, Integer waitlistPosition, String reasonCode) {}

    public record MyDraw(
            long dropId,
            String drawStatus,
            String entry,
            String entryRef,
            Long skuId,
            String skuName,
            Integer quota,
            DrawResult drawResult) {
        RegistrationDraw registrationDraw() {
            return drawResult == null ? new RegistrationDraw(entryRef, null, null, null, null)
                    : new RegistrationDraw(entryRef, drawResult.outcome(), drawResult.bucketRank(),
                            drawResult.waitlistPosition(), drawResult.reasonCode());
        }
    }

    public MyDraw find(long userId, long dropId) {
        drops.requireVisible(dropId);
        var rows = mapper.rows(userId, List.of(dropId));
        return rows.isEmpty()
                ? new MyDraw(dropId, "PENDING", "NOT_FROZEN", null, null, null, null, null)
                : MyDrawRules.resolve(rows.get(0));
    }

    public Map<Long, RegistrationDraw> forUser(long userId, Collection<Long> dropIds) {
        var result = new HashMap<Long, RegistrationDraw>();
        if (!dropIds.isEmpty()) {
            for (var row : mapper.rows(userId, dropIds)) {
                var my = MyDrawRules.resolve(row);
                if (my.entryRef() != null)
                    result.put(my.dropId(), my.registrationDraw());
            }
        }
        return result;
    }
}
