package com.fairdrop.skin;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 按 fairdrop.skin 选出当前外壳的三个扩展点实现。
 *
 * <p>每个外壳为三个接口各提供一个 Spring Bean，skin() 返回外壳 id。启动时如果配置的外壳缺少任何一个实现，
 * 或者同一外壳有两个实现，直接启动失败，而不是等到请求进来才报错。
 */
@Component
public class SkinRegistry {

    private static final Logger log = LoggerFactory.getLogger(SkinRegistry.class);

    private final String activeSkin;
    private final EligibilityPolicy eligibility;
    private final QuotaBucketing quotaBucketing;
    private final FulfillmentMethod fulfillment;

    public SkinRegistry(@Value("${fairdrop.skin}") String activeSkin,
                        List<EligibilityPolicy> eligibilityPolicies,
                        List<QuotaBucketing> bucketings,
                        List<FulfillmentMethod> fulfillments) {
        this.activeSkin = activeSkin;
        this.eligibility = pick(activeSkin, "EligibilityPolicy", eligibilityPolicies, EligibilityPolicy::skin);
        this.quotaBucketing = pick(activeSkin, "QuotaBucketing", bucketings, QuotaBucketing::skin);
        this.fulfillment = pick(activeSkin, "FulfillmentMethod", fulfillments, FulfillmentMethod::skin);
        log.info("当前外壳：{}（资格规则 {}，分桶 {}，履约 {}）", activeSkin,
                eligibility.getClass().getSimpleName(), quotaBucketing.getClass().getSimpleName(),
                fulfillment.getClass().getSimpleName());
    }

    private static <T> T pick(String skin, String kind, List<T> candidates, Function<T, String> skinOf) {
        List<T> matched = candidates.stream().filter(c -> skin.equals(skinOf.apply(c))).toList();
        if (matched.size() == 1) {
            return matched.get(0);
        }
        String available = candidates.stream().map(skinOf).distinct().sorted().collect(Collectors.joining(", "));
        if (matched.isEmpty()) {
            throw new IllegalStateException("fairdrop.skin=" + skin + " 没有 " + kind + " 实现，可选外壳：[" + available + "]");
        }
        throw new IllegalStateException("fairdrop.skin=" + skin + " 有 " + matched.size() + " 个 " + kind + " 实现，只能有一个");
    }

    public String activeSkin() {
        return activeSkin;
    }

    public EligibilityPolicy eligibility() {
        return eligibility;
    }

    public QuotaBucketing quotaBucketing() {
        return quotaBucketing;
    }

    public FulfillmentMethod fulfillment() {
        return fulfillment;
    }
}
