package com.fairdrop.store;

import com.fairdrop.common.BizException;
import com.fairdrop.common.PageResult;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 门店的增改查和停用。
 *
 * <p>这里没有 @Transactional：每个写操作都只有一条 SQL，一条语句本身就是原子的。
 * 要写多张表的操作才需要事务，例子见发售的新建草稿（AdminDropService）。
 *
 * <p>门店只停用、不删除。后续章节的提货预约、核销记录会按 store_id 引用门店，表之间又没有外键
 * （要分库分表，见 schema.sql），删掉门店之后这些记录就查不到门店名和地址了。停用还能恢复，删除不能。
 * 代价是停用的门店仍然占着名字（门店名唯一）。
 */
@Service
public class StoreService {

    private final StoreMapper storeMapper;

    public StoreService(StoreMapper storeMapper) {
        this.storeMapper = storeMapper;
    }

    /** 用户端的门店列表，只列启用的。门店数量少，这一批直接查库；「附近门店」在后续章节用 GEO 做。 */
    public List<StoreView> listEnabled() {
        return storeMapper.selectEnabled().stream().map(StoreView::of).toList();
    }

    public StoreView create(StoreForm form) {
        Store store = new Store();
        copyForm(form, store);
        store.setEnabled(true);
        try {
            storeMapper.insert(store);
        } catch (DuplicateKeyException e) {
            throw nameTaken(form.name());
        }
        return StoreView.of(store);
    }

    /** 整体覆盖除启用状态以外的字段。启用、停用走单独的接口。 */
    public StoreView update(long storeId, StoreForm form) {
        Store store = new Store();
        store.setId(storeId);
        copyForm(form, store);
        int updated;
        try {
            // enabled 是 null，updateById 不会把它写进 SET，启用状态保持不变
            updated = storeMapper.updateById(store);
        } catch (DuplicateKeyException e) {
            throw nameTaken(form.name());
        }
        if (updated == 0) {
            throw notFound();
        }
        return get(storeId);
    }

    public StoreView get(long storeId) {
        Store store = storeMapper.selectById(storeId);
        if (store == null) {
            throw notFound();
        }
        return StoreView.of(store);
    }

    /** 管理端列表，含停用的门店。name 为空时不按名字过滤。 */
    public PageResult<StoreView> page(String name, int page, int size) {
        String keyword = StringUtils.hasText(name) ? name.trim() : null;
        long total = storeMapper.countByName(keyword);
        List<StoreView> items = storeMapper.selectPageByName(keyword, PageResult.offsetOf(page, size), size)
                .stream().map(StoreView::of).toList();
        return new PageResult<>(items, total, page, size);
    }

    /** 停用。重复停用不报错，结果一样。 */
    public StoreView disable(long storeId) {
        return setEnabled(storeId, false);
    }

    public StoreView enable(long storeId) {
        return setEnabled(storeId, true);
    }

    private StoreView setEnabled(long storeId, boolean enabled) {
        if (storeMapper.updateEnabled(storeId, enabled) == 0) {
            throw notFound();
        }
        return get(storeId);
    }

    private static void copyForm(StoreForm form, Store store) {
        store.setName(form.name().trim());
        store.setX(form.x());
        store.setY(form.y());
        store.setAddress(form.address().trim());
        store.setOpenTime(form.openTime());
        store.setCloseTime(form.closeTime());
    }

    /**
     * 名字重复靠唯一索引 uk_store_name 拦，不先查一遍「有没有同名的」：
     * 两个请求同时查，都查不到，接着都插入，先查后插挡不住。
     */
    private static BizException nameTaken(String name) {
        return BizException.conflict("STORE_NAME_TAKEN", "已经有叫「" + name.trim() + "」的门店了（含已停用的）");
    }

    private static BizException notFound() {
        return BizException.notFound("STORE_NOT_FOUND", "门店不存在");
    }
}
