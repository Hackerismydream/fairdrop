package com.fairdrop.registration;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.DropView.SkuView;
import java.util.List;

/**
 * 409 REGISTRATION_SKU_LOCKED：登记过以后换了款式。三种确认模式共用。
 *
 * <p>detail 写款式名，Problem Details 另带 skuId、skuName 两个扩展字段，前端直接拿来显示，不用再查一次「我的登记」。
 * 款式名从这次请求已经查出来的这场发售的全部款式里取（登记前判「款式属于这场发售」时一次查出），不多查库；
 * 取不到时 detail 退回写 id，也不带 skuName。
 *
 * <p>核对模式下库里没有行的那个分支不用这里：Redis 记的首次款式可能不是最终落库的，不点名，见 {@link #unnamed()}。
 */
public final class SkuLocked {

    public static final String CODE = "REGISTRATION_SKU_LOCKED";

    private SkuLocked() {
    }

    /** @param skuId 他登记的款式（首次受理的，或者库里的）；skus 这场发售的全部款式 */
    public static BizException of(long skuId, List<SkuView> skus) {
        String name = skus.stream().filter(s -> s.id() == skuId).map(SkuView::name).findFirst().orElse(null);
        String chosen = name == null ? "款式 " + skuId : "「" + name + "」";
        return BizException.conflict(CODE, "你在这场发售已经选了" + chosen + "，登记后不能更换；登记状态请查看「我的登记」")
                .with("skuId", skuId)
                .with("skuName", name);
    }

    /** 核对模式下库里还没有行：不点名款式，也不带 skuId、skuName。 */
    public static BizException unnamed() {
        return BizException.conflict(CODE, "你在这场发售已经提交过登记，登记后不能更换款式；最终款式以「我的登记」为准");
    }
}
