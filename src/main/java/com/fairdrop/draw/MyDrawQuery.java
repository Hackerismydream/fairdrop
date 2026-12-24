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

    private final java.util.Optional<WaitlistLookup> waitlist;

    MyDrawQuery(DropQueryService drops, MyDrawMapper mapper, java.util.Optional<WaitlistLookup> waitlist) {
        this.waitlist = waitlist;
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
                : resolve(rows).get(0);
    }

    private List<MyDraw> resolve(List<MyDrawMapper.Row> rows) {
        var keys = rows.stream().filter(r -> "PUBLISHED".equals(r.status()) && Boolean.FALSE.equals(r.won()))
                .map(r -> new WaitlistLookup.WaitlistKey(r.dropId(), r.bucketKey(), r.bucketRank())).toList();
        var lost = keys.isEmpty() ? java.util.Set.<WaitlistLookup.WaitlistKey>of()
                : waitlist.map(w -> w.lost(keys)).orElseGet(java.util.Set::of);
        return rows.stream().map(r -> {
            var my = MyDrawRules.resolve(r);
            if (r.bucketRank() == null || !lost.contains(new WaitlistLookup.WaitlistKey(r.dropId(), r.bucketKey(), r.bucketRank()))) return my;
            return new MyDraw(my.dropId(), my.drawStatus(), my.entry(), my.entryRef(), my.skuId(), my.skuName(),
                    my.quota(), new DrawResult("LOST", r.bucketRank(), null, null));
        }).toList();
    }

    public Map<Long, RegistrationDraw> forUser(long userId, Collection<Long> dropIds) {
        var result = new HashMap<Long, RegistrationDraw>();
        if (!dropIds.isEmpty()) {
            for (var my : resolve(mapper.rows(userId, dropIds))) {
                if (my.entryRef() != null)
                    result.put(my.dropId(), my.registrationDraw());
            }
        }
        return result;
    }
}
