package com.fairdrop.store;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalTime;

/**
 * 新建、修改门店的请求体。修改是整体覆盖，所以每个字段都必填。
 *
 * <p>长度和取值范围跟表结构一致（schema.sql 里的 VARCHAR 长度和 CHECK 约束）。在这里先拦下来回 400；
 * 漏拦的话，数据库会拒绝写入，用户拿到的是 500。
 */
public record StoreForm(
        @NotBlank(message = "门店名称不能为空")
        @Size(max = 64, message = "门店名称最多 64 个字")
        String name,

        // 范围和 Redis GEO 一致，后续章节把门店写进 GEO 时不会被拒
        @NotNull(message = "经度不能为空")
        @DecimalMin(value = "-180", message = "经度要在 -180 到 180 之间")
        @DecimalMax(value = "180", message = "经度要在 -180 到 180 之间")
        Double x,

        @NotNull(message = "纬度不能为空")
        @DecimalMin(value = "-85.05112878", message = "纬度要在 -85.05112878 到 85.05112878 之间")
        @DecimalMax(value = "85.05112878", message = "纬度要在 -85.05112878 到 85.05112878 之间")
        Double y,

        @NotBlank(message = "地址不能为空")
        @Size(max = 255, message = "地址最多 255 个字")
        String address,

        @NotNull(message = "营业开始时间不能为空")
        LocalTime openTime,

        @NotNull(message = "营业结束时间不能为空")
        LocalTime closeTime) {

    /**
     * 两个字段之间的关系也是参数校验，写成 @AssertTrue，和单个字段的校验走同一个 400 响应，
     * errors 里的 field 是 openTimeBeforeCloseTime。有一个为空时交给上面的 @NotNull 报错，这里不重复报。
     */
    @AssertTrue(message = "营业开始时间要早于结束时间（这一批不支持跨零点营业）")
    public boolean isOpenTimeBeforeCloseTime() {
        return openTime == null || closeTime == null || openTime.isBefore(closeTime);
    }
}
