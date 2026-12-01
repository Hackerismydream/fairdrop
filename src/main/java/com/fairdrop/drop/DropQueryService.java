package com.fairdrop.drop;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.common.BizException;
import com.fairdrop.skin.SkinRegistry;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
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

    public List<Long> listedIdsInActiveSkin() {
        return dropMapper.selectListedForUser(skins.activeSkin()).stream().map(Drop::getId).toList();
    }

    /** 用户可见的单场发售；草稿、已取消、其他外壳的一律当作不存在。 */
    public Drop requireVisible(long dropId) {
        Drop drop = requireInActiveSkin(dropId);
        if (drop.getStatus() != DropStatus.PUBLISHED && drop.getStatus() != DropStatus.DRAWN) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        return drop;
    }

    public DropView viewVisible(long dropId) {
        return DropView.of(requireVisible(dropId), skuMapper.selectByDropId(dropId), now());
    }

    public Drop requireInActiveSkin(long dropId) {
        Drop drop = requireExists(dropId);
        if (!skins.activeSkin().equals(drop.getSkin())) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        return drop;
    }

    public PublishingDrop publishingView(long dropId) {
        return publishingView(requireExists(dropId));
    }

    /** 使用调用方已经读到的发售行，保留它在加锁后看到的版本。 */
    public PublishingDrop publishingView(Drop drop) {
        return PublishingDrop.of(drop, skuMapper.selectByDropId(drop.getId()));
    }

    /** 截止和冻结用同一次扫描采样的应用时间。 */
    public List<Long> publishedClosedIds(LocalDateTime asOf) {
        return dropMapper.publishedClosedIds(skins.activeSkin(), asOf);
    }

    public Map<Long, DropStatus> statusesInActiveSkin(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return dropMapper.selectList(new LambdaQueryWrapper<Drop>()
                        .select(Drop::getId, Drop::getStatus)
                        .eq(Drop::getSkin, skins.activeSkin()).in(Drop::getId, ids))
                .stream().collect(Collectors.toMap(Drop::getId, Drop::getStatus));
    }

    private Drop requireExists(long id) {
        Drop drop = dropMapper.selectById(id);
        if (drop == null) throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        return drop;
    }

    public List<Long> publishedIds() {
        return dropMapper
                .selectList(
                        new LambdaQueryWrapper<Drop>()
                                .select(Drop::getId)
                                .eq(Drop::getSkin, skins.activeSkin())
                                .eq(Drop::getStatus, DropStatus.PUBLISHED))
                .stream()
                .map(Drop::getId)
                .toList();
    }

    public List<DropTimes> timesBetween(LocalDateTime from, LocalDateTime to) {
        return dropMapper
                .selectList(
                        new LambdaQueryWrapper<Drop>()
                                .select(
                                        Drop::getId,
                                        Drop::getOpensAt,
                                        Drop::getClosesAt,
                                        Drop::getDrawAt)
                                .eq(Drop::getSkin, skins.activeSkin())
                                .in(Drop::getStatus, DropStatus.PUBLISHED, DropStatus.DRAWN)
                                .and(
                                        q ->
                                                q.between(Drop::getOpensAt, from, to)
                                                        .or()
                                                        .between(Drop::getClosesAt, from, to)
                                                        .or()
                                                        .between(Drop::getDrawAt, from, to)))
                .stream()
                .map(d -> new DropTimes(d.getId(), d.getOpensAt(), d.getClosesAt(), d.getDrawAt()))
                .toList();
    }

    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private List<DropView> toViews(List<Drop> drops) {
        List<DropSku> skus = skuMapper.selectByDropIds(drops.stream().map(Drop::getId).toList());
        return DropView.listOf(drops, skus, now());
    }
}
