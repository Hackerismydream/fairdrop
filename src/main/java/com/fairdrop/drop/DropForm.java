package com.fairdrop.drop;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 新建、修改草稿的请求体。修改是整体覆盖，款式也整组替换。时间是业务时区（Asia/Shanghai）的本地时间，不带时区。
 *
 * <p>草稿可以先不填款式（款式往往最后才定），传空列表 []；发布时才要求至少一个。
 * 时间先后、名额这些规则在存草稿时就要满足：表上有 CHECK 约束，不满足的写不进库。
 */
public record DropForm(
        @NotBlank(message = "标题不能为空")
        @Size(max = 128, message = "标题最多 128 个字")
        String title,

        @NotNull(message = "开放登记时间不能为空")
        LocalDateTime opensAt,

        @NotNull(message = "登记截止时间不能为空")
        LocalDateTime closesAt,

        @NotNull(message = "抽签时间不能为空")
        LocalDateTime drawAt,

        @NotNull(message = "付款窗口不能为空")
        @Min(value = 1, message = "付款窗口要在 1 到 1440 分钟之间")
        @Max(value = 1440, message = "付款窗口要在 1 到 1440 分钟之间")
        Integer paymentWindowMinutes,

        // 不允许省略：修改是整组替换，漏传 skus 不能被当成「清空款式」
        @NotNull(message = "款式列表不能省略，还没有款式时传 []")
        @Size(max = 20, message = "一场发售最多 20 个款式")
        List<@NotNull(message = "款式不能为空") @Valid SkuForm> skus) {

    public record SkuForm(
            @NotBlank(message = "款式名不能为空")
            @Size(max = 64, message = "款式名最多 64 个字")
            String name,

            @NotNull(message = "名额不能为空")
            @Min(value = 1, message = "名额要大于 0")
            Integer totalQuota, @Min(0) @Max(10_000_000) int priceCents) {
        public SkuForm(String name, Integer totalQuota) { this(name, totalQuota, 0); }
    }

    /** 截止时间不含：opensAt 等于 closesAt 的话一刻也开放不了。 */
    @AssertTrue(message = "开放登记时间要早于登记截止时间")
    public boolean isOpensAtBeforeClosesAt() {
        return opensAt == null || closesAt == null || opensAt.isBefore(closesAt);
    }

    @AssertTrue(message = "抽签时间不能早于登记截止时间")
    public boolean isDrawAtNotBeforeClosesAt() {
        return closesAt == null || drawAt == null || !drawAt.isBefore(closesAt);
    }
}
