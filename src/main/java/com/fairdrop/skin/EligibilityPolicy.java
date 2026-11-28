package com.fairdrop.skin;

import com.fairdrop.drop.Drop;

/**
 * 扩展点一：谁能登记（资格规则）。
 *
 * <p>只回答「这个人有没有资格参加这场发售」。发售是否在登记期、名额还剩多少、是否已经登记过，
 * 都不归它管，由登记流程自己判断。这样换外壳时只换规则，登记流程不动。
 *
 * <p>各外壳的规则举例：潮玩要求实名；演唱会要求实名且同行人也实名（后续）；校园要求学号认证（后续）。
 */
public interface EligibilityPolicy {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    EligibilityResult check(Registrant registrant, Drop drop);
}
