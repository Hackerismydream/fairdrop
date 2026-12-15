package com.fairdrop.skin.sneaker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairdrop.drop.Drop;
import com.fairdrop.skin.EligibilityResult;
import com.fairdrop.skin.QuotaBucketing.BucketingInput;
import com.fairdrop.skin.QuotaBucketing.SkuQuota;
import com.fairdrop.skin.Registrant;
import java.util.List;
import org.junit.jupiter.api.Test;

class SneakerSkinTest {

    private final SneakerEligibilityPolicy policy = new SneakerEligibilityPolicy();

    @Test
    void realNameVerifiedUser_isEligible() {
        EligibilityResult result = policy.check(new Registrant(1L, true), new Drop());
        assertThat(result.eligible()).isTrue();
        assertThat(result.reasonCode()).isNull();
    }

    @Test
    void unverifiedUser_isDenied_withReason() {
        EligibilityResult result = policy.check(new Registrant(1L, false), new Drop());
        assertThat(result.eligible()).isFalse();
        assertThat(result.reasonCode()).isEqualTo("REAL_NAME_REQUIRED");
        assertThat(result.message()).isEqualTo("球鞋发售需要先完成实名认证");
    }

    @Test
    void allThreeExtensionPoints_declareSneakerSkin() {
        assertThat(policy.skin()).isEqualTo(SneakerSkin.ID);
        assertThat(new SneakerQuotaBucketing().skin()).isEqualTo(SneakerSkin.ID);
        assertThat(new SneakerFulfillmentMethod().skin()).isEqualTo(SneakerSkin.ID);
    }

    @Test
    void quotaComesFromTheMatchingSize() {
        var buckets = new SneakerQuotaBucketing();
        var quotas = List.of(new SkuQuota(1, 7), new SkuQuota(2, 3));
        assertThat(buckets.quotaOf(quotas, "sku:1")).isEqualTo(7);
        assertThat(buckets.quotaOf(quotas, "sku:2")).isEqualTo(3);
        assertThatThrownBy(() -> buckets.quotaOf(quotas, "sku:3")).isInstanceOf(IllegalStateException.class)
                .hasMessage("冻结名单的桶没有发布名额");
    }

    @Test
    void bucketsBySku_andUsesStorePickup() {
        assertThat(new SneakerQuotaBucketing().bucketOf(new BucketingInput(1L, 2L, 3L))).isEqualTo("sku:3");
        assertThat(new SneakerFulfillmentMethod().type()).isEqualTo("STORE_PICKUP");
    }
}
