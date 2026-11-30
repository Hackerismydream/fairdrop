package com.fairdrop.registration;

import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropPhase;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.skin.SkinRegistry;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 「我的登记」列表：GET /api/users/me/registrations。只看库里的行，不查 Redis，三种确认模式都一样。
 *
 * <p>最多五条 SQL，不发 COUNT，也不逐行查：
 * <ol>
 *   <li>当前外壳下已发布、已抽签、已取消的发售（几十行）；</li>
 *   <li>这个人在这些发售里的登记，按落库时间倒序，多取一条判断有没有下一页；</li>
 *   <li>这一页涉及的发售的款式。</li>
 *   <li>这一页的本人抽签结果。</li>
 *   <li>有候补时，批量读取相应桶的递补进度。</li>
 * </ol>
 * 不用 MyBatis-Plus 的分页插件：它会先发一条 COUNT。前端只要「还有没有下一页」，不要总数。
 * 外壳下一场发售都没有时只发第 1 条；这一页为空时只发前两条。
 *
 * <p>去重位在、库里还没有行的（处理中、核对中）不在列表里，要看发售详情页的 /registrations/me。
 */
@Service
public class MyRegistrationListService {

    private final DropMapper dropMapper;
    private final RegistrationMapper registrationMapper;
    private final DropSkuMapper skuMapper;
    private final DropQueryService dropQueryService;
    private final SkinRegistry skins;

    private final Optional<MyRegistrationDrawLookup> drawLookup;

    public MyRegistrationListService(DropMapper dropMapper, RegistrationMapper registrationMapper,
                                     DropSkuMapper skuMapper, DropQueryService dropQueryService, SkinRegistry skins,
                                     Optional<MyRegistrationDrawLookup> drawLookup) {
        this.dropMapper = dropMapper;
        this.registrationMapper = registrationMapper;
        this.skuMapper = skuMapper;
        this.dropQueryService = dropQueryService;
        this.skins = skins;
        this.drawLookup = drawLookup;
    }

    /**
     * 列表里的一项。匿名编号和抽签结果在对应阶段出现，空字段省略。
     *
     * @param dropStatus PUBLISHED、DRAWN 或 CANCELLED（前端把 CANCELLED 标成「已取消」）
     * @param phase      按服务端时钟现算的登记阶段，取消的是 UNAVAILABLE
     * @param skuName    款式被删掉的话是 null（发布后不能改款式，正常不会）
     * @param acceptedAt 受理时间（库里的 accepted_at）
     */
    public record Item(long dropId, String dropTitle, DropStatus dropStatus, DropPhase phase, long skuId,
                       String skuName, LocalDateTime acceptedAt, String entryRef, MyRegistrationDrawLookup.DrawResult drawResult) {
    }

    /** 一页。没有 total：要总数就得多发一条 COUNT。 */
    public record Page(List<Item> items, int page, int size, boolean hasMore) {
    }

    // 公布同时修改发售状态和抽签结果；分页各条 SELECT 必须看到同一次提交。
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page list(long userId, int page, int size) {
        Map<Long, Drop> drops = dropMapper.selectListedForUser(skins.activeSkin()).stream()
                .collect(Collectors.toMap(Drop::getId, Function.identity()));
        if (drops.isEmpty()) {
            return new Page(List.of(), page, size, false);
        }
        List<Registration> rows = registrationMapper.selectPageOfUser(userId, drops.keySet(), size + 1,
                (long) (page - 1) * size);
        boolean hasMore = rows.size() > size;
        if (hasMore) {
            rows = rows.subList(0, size);
        }
        if (rows.isEmpty()) {
            return new Page(List.of(), page, size, false);
        }
        var ids = rows.stream().map(Registration::getDropId).distinct().toList();
        Map<Long, String> skuNames = skuMapper.selectByDropIds(ids).stream()
                .collect(Collectors.toMap(DropSku::getId, DropSku::getName));
        var draws = drawLookup.map(lookup -> lookup.forUser(userId, ids)).orElse(Map.of());
        LocalDateTime now = dropQueryService.now();
        List<Item> items = new ArrayList<>(rows.size());
        for (Registration r : rows) {
            Drop d = drops.get(r.getDropId());
            var draw = draws.get(d.getId());
            items.add(new Item(d.getId(), d.getTitle(), d.getStatus(), d.phaseAt(now), r.getSkuId(),
                    skuNames.get(r.getSkuId()), r.getAcceptedAt(), draw == null ? null : draw.entryRef(),
                    draw == null ? null : draw.drawResult()));
        }
        return new Page(items, page, size, hasMore);
    }
}
