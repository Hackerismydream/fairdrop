package com.fairdrop.drop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairdrop.common.BizException;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 发布前检查（{@link AdminDropService#checkPublishable}）的单元测试，不起 Spring、不连库。
 * 名额 ≤ 0 的款式经接口写不进库（请求校验和表上的 CHECK 都会拦），只能在这里测。
 */
class PublishRulesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 29, 12, 0);

    @Test
    void validDraft_passes() {
        assertThatCode(() -> AdminDropService.checkPublishable(drop(1, 25, 26), List.of(sku("A", 10)), NOW))
                .doesNotThrowAnyException();
    }

    @Test
    void alreadyOpenButNotClosed_passes() {
        assertThatCode(() -> AdminDropService.checkPublishable(drop(-1, 1, 2), List.of(sku("A", 10)), NOW))
                .doesNotThrowAnyException();
    }

    @Test
    void opensNotBeforeCloses_isRejected() {
        assertRejected(drop(5, 5, 6), List.of(sku("A", 10)), "DROP_TIME_INVALID");
    }

    @Test
    void drawBeforeCloses_isRejected() {
        assertRejected(drop(1, 5, 4), List.of(sku("A", 10)), "DROP_TIME_INVALID");
    }

    @Test
    void closesAtNow_isRejected() {
        // 截止时间不含：now 等于 closesAt 时已经截止
        assertRejected(drop(-2, 0, 1), List.of(sku("A", 10)), "DROP_ALREADY_CLOSED");
    }

    @Test
    void noSkus_isRejected() {
        assertRejected(drop(1, 25, 26), List.of(), "DROP_SKUS_EMPTY");
    }

    @Test
    void skuWithZeroQuota_isRejected() {
        assertRejected(drop(1, 25, 26), List.of(sku("A", 10), sku("B", 0)), "DROP_SKU_QUOTA_INVALID");
    }

    private static void assertRejected(Drop drop, List<DropSku> skus, String code) {
        assertThatThrownBy(() -> AdminDropService.checkPublishable(drop, skus, NOW))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.status().value()).isEqualTo(409);
                });
    }

    /** 开放、截止、抽签时间，按「距 NOW 多少小时」给。 */
    private static Drop drop(int opensInHours, int closesInHours, int drawInHours) {
        Drop drop = new Drop();
        drop.setId(1L);
        drop.setOpensAt(NOW.plusHours(opensInHours));
        drop.setClosesAt(NOW.plusHours(closesInHours));
        drop.setDrawAt(NOW.plusHours(drawInHours));
        drop.setStatus(DropStatus.PUBLISHED);
        return drop;
    }

    private static DropSku sku(String name, int totalQuota) {
        return DropSku.of(1L, name, totalQuota);
    }
}
