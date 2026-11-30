package com.fairdrop.announcement;

import static com.fairdrop.announcement.domain.VerdictPolicy.Verdict.*;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.announcement.domain.*;
import com.fairdrop.announcement.domain.Extraction.Value;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.*;
import java.util.*;

class VerdictPolicyTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 28);
    static final Set<String> REQUIRED =
            Set.of("registrationOpensAt", "registrationClosesAt", "skuName");
    static final String BODY = "1月1日上午9点收签，次日晚上九点结束。雪·灯Ａ款 | 二十只 | 12.30元。";

    VerdictPolicy.Result compare(String name, String quantityQuote, Long price, boolean opens) {
        var config =
                new RuleConfig(
                        OffsetDateTime.parse("2027-01-01T09:00:48+08:00"),
                        OffsetDateTime.parse("2027-01-02T21:00:11+08:00"),
                        OffsetDateTime.parse("2027-01-03T08:00:00+08:00"),
                        30,
                        List.of(new RuleConfig.Sku("雪灯a款", 20, price)));
        var extraction =
                new Extraction(
                        opens ? new Value<>("01-01T09:00", "1月1日上午9点") : null,
                        new Value<>("01-02T21:00", "次日晚上九点"),
                        null,
                        null,
                        null,
                        List.of(
                                new Extraction.Sku(
                                        new Value<>(name, "雪·灯Ａ款"),
                                        new Value<>(20, quantityQuote),
                                        new Value<>("12.30", "12.30元"))));
        return VerdictPolicy.check(extraction, config, BODY, TODAY, REQUIRED);
    }

    @ParameterizedTest
    @CsvSource(
            value = {
                "null,NOT_CONFIGURED,CONSISTENT",
                "1230,MATCH,CONSISTENT",
                "0,MISMATCH,INCONSISTENT",
                "1229,MISMATCH,INCONSISTENT"
            },
            nullValues = "null")
    void checksConfiguredPriceIncludingZero(Long price, String status, String verdict) {
        var result = compare("雪·灯Ａ款", "雪灯a款二十只", price, true);
        assertThat(result.verdict().name()).isEqualTo(verdict);
        assertThat(result.fields())
                .filteredOn(f -> f.field().equals("skuPrice"))
                .singleElement()
                .satisfies(f -> assertThat(f.status().name()).isEqualTo(status));
    }

    @Test
    void requiredMissingAndUnverifiedAndUnknownSku() {
        assertThat(compare("雪灯a款", "二十只", null, false).reasonCode()).isEqualTo("REQUIRED_MISSING");
        assertThat(compare("雪灯a款", "后台配置显示二十只", null, true).reasonCode())
                .isEqualTo("QUOTE_NOT_FOUND");
        assertThat(compare("雪灯a款", "！！", null, true).verdict()).isEqualTo(UNDETERMINED);
        assertThat(compare("雪灯b款", "不存在", null, false).fields())
                .anyMatch(f -> f.status() == FieldRule.Status.UNKNOWN_SKU);
        assertThat(compare("雪灯b款", "不存在", null, false).verdict()).isEqualTo(INCONSISTENT);
    }

    @Test
    void configurableQuantityRequirementAppliesToEveryNamedSku() {
        var at = OffsetDateTime.parse("2027-01-01T09:00:00+08:00");
        var config =
                new RuleConfig(
                        at,
                        at.plusDays(1),
                        at.plusDays(2),
                        30,
                        List.of(
                                new RuleConfig.Sku("甲", 20, null),
                                new RuleConfig.Sku("乙", 10, null)));
        var extracted =
                new Extraction(
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of(
                                new Extraction.Sku(
                                        new Value<>("甲", "甲"), new Value<>(20, "20份"), null),
                                new Extraction.Sku(new Value<>("乙", "乙"), null, null)));
        assertThat(
                        VerdictPolicy.check(
                                        extracted, config, "甲20份，乙。", TODAY, Set.of("skuQuantity"))
                                .reasonCode())
                .isEqualTo("REQUIRED_MISSING");
        assertThat(
                        VerdictPolicy.check(extracted, config, "甲20份，乙。", TODAY, Set.of("skuPrice"))
                                .verdict())
                .isEqualTo(CONSISTENT);
    }

    @Test
    void resolvesLeapDayAndRejectsImpossibleDate() {
        assertThat(YearResolver.resolve("02-29T09:00", LocalDate.of(2023, 12, 27)).getYear())
                .isEqualTo(2024);
        assertThatThrownBy(() -> YearResolver.resolve("02-30T09:00", TODAY))
                .isInstanceOf(DateTimeException.class);
    }
}
