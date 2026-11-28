package com.fairdrop.skin.trendytoy;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.drop.Drop;
import com.fairdrop.skin.EligibilityResult;
import com.fairdrop.skin.QuotaBucketing.BucketingInput;
import com.fairdrop.skin.Registrant;
import org.junit.jupiter.api.Test;

class TrendyToySkinTest {

    private final TrendyToyEligibilityPolicy policy = new TrendyToyEligibilityPolicy();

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
        assertThat(result.reasonCode()).isEqualTo(TrendyToyEligibilityPolicy.REASON_REAL_NAME_REQUIRED);
        assertThat(result.message()).isNotBlank();
    }

    @Test
    void allThreeExtensionPoints_declareTrendyToySkin() {
        assertThat(policy.skin()).isEqualTo(TrendyToySkin.ID);
        assertThat(new TrendyToyQuotaBucketing().skin()).isEqualTo(TrendyToySkin.ID);
        assertThat(new TrendyToyFulfillmentMethod().skin()).isEqualTo(TrendyToySkin.ID);
    }

    @Test
    void skeletons_returnPlaceholderValues() {
        assertThat(new TrendyToyQuotaBucketing().bucketOf(new BucketingInput(1L, 2L, 3L))).isEqualTo("sku:3");
        assertThat(new TrendyToyFulfillmentMethod().type()).isEqualTo("STORE_PICKUP");
    }
}
