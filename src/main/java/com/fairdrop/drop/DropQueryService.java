package com.fairdrop.drop;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.common.BizException;
import com.fairdrop.skin.SkinRegistry;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class DropQueryService {

    private static final int LIST_LIMIT = 100;

    private final DropMapper dropMapper;
    private final DropSkuMapper skuMapper;
    private final SkinRegistry skins;
    private final Clock clock;

    public DropQueryService(DropMapper dropMapper, DropSkuMapper skuMapper, SkinRegistry skins, Clock clock) {
        this.dropMapper = dropMapper;
        this.skuMapper = skuMapper;
        this.skins = skins;
        this.clock = clock;
    }

    /** 用户可见的发售：当前外壳下、已发布或已抽签的。 */
    public List<DropView> listVisible() {
        List<Drop> drops = dropMapper.selectList(new LambdaQueryWrapper<Drop>()
                .eq(Drop::getSkin, skins.activeSkin())
                .in(Drop::getStatus, DropStatus.PUBLISHED, DropStatus.DRAWN)
                .orderByDesc(Drop::getOpensAt)
                .last("LIMIT " + LIST_LIMIT));
        return toViews(drops);
    }

    /** 管理端：所有外壳、所有状态。 */
    public List<DropView> listAll() {
        List<Drop> drops = dropMapper.selectList(new LambdaQueryWrapper<Drop>()
                .orderByDesc(Drop::getId)
                .last("LIMIT " + LIST_LIMIT));
        return toViews(drops);
    }

    /** 用户可见的单场发售；草稿、已取消、其他外壳的一律当作不存在。 */
    public Drop requireVisible(long dropId) {
        Drop drop = dropMapper.selectById(dropId);
        boolean visible = drop != null
                && skins.activeSkin().equals(drop.getSkin())
                && (drop.getStatus() == DropStatus.PUBLISHED || drop.getStatus() == DropStatus.DRAWN);
        if (!visible) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        return drop;
    }

    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    /** 一次查出这批发售的全部款式，避免每场发售查一次。 */
    private List<DropView> toViews(List<Drop> drops) {
        if (drops.isEmpty()) {
            return List.of();
        }
        List<Long> ids = drops.stream().map(Drop::getId).toList();
        Map<Long, List<DropSku>> skusByDrop = skuMapper.selectList(new LambdaQueryWrapper<DropSku>()
                        .in(DropSku::getDropId, ids)
                        .orderByAsc(DropSku::getId))
                .stream()
                .collect(Collectors.groupingBy(DropSku::getDropId));
        LocalDateTime now = now();
        return drops.stream()
                .map(d -> DropView.of(d, skusByDrop.getOrDefault(d.getId(), List.of()), now))
                .toList();
    }
}
