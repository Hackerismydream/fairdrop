package com.fairdrop.skin.trendytoy;

import com.fairdrop.drop.Drop;
import com.fairdrop.skin.EligibilityPolicy;
import com.fairdrop.skin.EligibilityResult;
import com.fairdrop.skin.Registrant;
import org.springframework.stereotype.Component;

/**
 * 潮玩的资格规则：完成实名才能登记。
 *
 * <p>实名加上 fd_user.real_name_hash 的唯一索引，保证一个证件只对应一个账号，
 * 再加上登记表 (drop_id, user_id) 唯一索引，合起来就是「一人一签」。
 */
@Component
public class TrendyToyEligibilityPolicy implements EligibilityPolicy {

    public static final String REASON_REAL_NAME_REQUIRED = "REAL_NAME_REQUIRED";

    @Override
    public String skin() {
        return TrendyToySkin.ID;
    }

    @Override
    public EligibilityResult check(Registrant registrant, Drop drop) {
        if (!registrant.realNameVerified()) {
            return EligibilityResult.deny(REASON_REAL_NAME_REQUIRED, "潮玩发售需要先完成实名认证");
        }
        return EligibilityResult.ok();
    }
}
