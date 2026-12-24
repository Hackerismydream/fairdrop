package com.fairdrop.skin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairdrop.skin.sneaker.SneakerEligibilityPolicy;
import com.fairdrop.skin.sneaker.SneakerFulfillmentMethod;
import com.fairdrop.skin.sneaker.SneakerQuotaBucketing;
import com.fairdrop.skin.trendytoy.TrendyToyEligibilityPolicy;
import com.fairdrop.skin.trendytoy.TrendyToyFulfillmentMethod;
import com.fairdrop.skin.trendytoy.TrendyToyQuotaBucketing;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SkinRegistryTest {

    /** 只装外壳相关的 Bean，不连数据库，验证 fairdrop.skin 的装配。 */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TrendyToyEligibilityPolicy.class, TrendyToyQuotaBucketing.class,
                    TrendyToyFulfillmentMethod.class, SneakerEligibilityPolicy.class,
                    SneakerQuotaBucketing.class, SneakerFulfillmentMethod.class, SkinRegistry.class);

    @Test
    void trendyToy_isSelectedByConfig() {
        runner.withPropertyValues("fairdrop.skin=trendy-toy").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            SkinRegistry skins = ctx.getBean(SkinRegistry.class);
            assertThat(skins.activeSkin()).isEqualTo("trendy-toy");
            assertThat(skins.eligibility()).isInstanceOf(TrendyToyEligibilityPolicy.class);
            assertThat(skins.quotaBucketing()).isInstanceOf(TrendyToyQuotaBucketing.class);
            assertThat(skins.fulfillment()).isInstanceOf(TrendyToyFulfillmentMethod.class);
        });
    }

    @Test
    void sneaker_isSelectedByConfig() {
        runner.withPropertyValues("fairdrop.skin=sneaker").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            SkinRegistry skins = ctx.getBean(SkinRegistry.class);
            assertThat(skins.activeSkin()).isEqualTo("sneaker");
            assertThat(skins.eligibility()).isInstanceOf(SneakerEligibilityPolicy.class);
            assertThat(skins.quotaBucketing()).isInstanceOf(SneakerQuotaBucketing.class);
            assertThat(skins.fulfillment()).isInstanceOf(SneakerFulfillmentMethod.class);
        });
    }

    @Test
    void unknownSkin_failsAtStartup_listingAvailableSkins() {
        runner.withPropertyValues("fairdrop.skin=concert").run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("fairdrop.skin=concert")
                    .hasMessageContaining("trendy-toy");
        });
    }

    @Test
    void twoImplementationsForSameSkin_isRejected() {
        assertThatThrownBy(() -> new SkinRegistry("trendy-toy",
                List.of(new TrendyToyEligibilityPolicy(), new TrendyToyEligibilityPolicy()),
                List.of(new TrendyToyQuotaBucketing()),
                List.of(new TrendyToyFulfillmentMethod())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("只能有一个");
    }
}
