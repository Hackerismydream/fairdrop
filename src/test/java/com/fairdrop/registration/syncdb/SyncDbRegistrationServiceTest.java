package com.fairdrop.registration.syncdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.registration.Registration;
import com.fairdrop.registration.RegistrationMapper;
import com.fairdrop.registration.RegistrationStatus;
import com.fairdrop.skin.SkinRegistry;
import com.fairdrop.skin.trendytoy.TrendyToyEligibilityPolicy;
import com.fairdrop.skin.trendytoy.TrendyToyFulfillmentMethod;
import com.fairdrop.skin.trendytoy.TrendyToyQuotaBucketing;
import com.fairdrop.user.User;
import com.fairdrop.user.UserRole;
import com.fairdrop.user.UserService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

/**
 * 同步写库的登记：判阶段、判资格、INSERT、重复键。数据库是假的（Mapper 用 Mockito），时钟是固定的，
 * 每个用例把「现在」放在截止前后不同的位置。
 */
class SyncDbRegistrationServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime OPENS = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final LocalDateTime CLOSES = LocalDateTime.of(2026, 12, 1, 12, 0);
    private static final long DROP_ID = 7;
    private static final long SKU_A = 70;
    private static final long SKU_B = 71;
    private static final long USER_ID = 42;

    private final DropQueryService dropQueryService = mock(DropQueryService.class);
    private final DropSkuMapper skuMapper = mock(DropSkuMapper.class);
    private final UserService userService = mock(UserService.class);
    private final RegistrationMapper registrationMapper = mock(RegistrationMapper.class);
    private static final SkinRegistry SKINS = new SkinRegistry("trendy-toy", List.of(new TrendyToyEligibilityPolicy()),
            List.of(new TrendyToyQuotaBucketing()), List.of(new TrendyToyFulfillmentMethod()));

    private Drop drop;

    @BeforeEach
    void setUp() {
        drop = new Drop();
        drop.setId(DROP_ID);
        drop.setSkin("trendy-toy");
        drop.setOpensAt(OPENS);
        drop.setClosesAt(CLOSES);
        drop.setStatus(DropStatus.PUBLISHED);
        when(dropQueryService.requireVisible(DROP_ID)).thenReturn(drop);
        when(skuMapper.selectByDropId(DROP_ID)).thenReturn(List.of(sku(SKU_A, "常规款"), sku(SKU_B, "隐藏款")));
        when(userService.require(USER_ID)).thenReturn(user(true));
    }

    // ---------- 登记阶段 ----------

    @Test
    void beforeOpening_is409NotOpen_andNothingIsWritten() {
        assertConflict(() -> at(OPENS.minusNanos(1_000_000)).register(USER_ID, DROP_ID, SKU_A), "REGISTRATION_NOT_OPEN");
        verify(registrationMapper, never()).insert(any(Registration.class));
    }

    @Test
    void openingInstant_isAlreadyOpen() {
        assertThat(at(OPENS).register(USER_ID, DROP_ID, SKU_A).status()).isEqualTo(RegistrationStatus.REGISTERED);
    }

    @Test
    void oneMillisecondBeforeClosing_isAccepted_andThatInstantIsTheAcceptedTime() {
        LocalDateTime now = CLOSES.minusNanos(1_000_000);

        SyncDbRegistrationService.Result result = at(now).register(USER_ID, DROP_ID, SKU_A);

        assertThat(result.status()).isEqualTo(RegistrationStatus.REGISTERED);
        Registration inserted = insertedRow();
        assertThat(inserted.getDropId()).isEqualTo(DROP_ID);
        assertThat(inserted.getUserId()).isEqualTo(USER_ID);
        assertThat(inserted.getSkuId()).isEqualTo(SKU_A);
        assertThat(inserted.getAcceptedAt()).isEqualTo(now);
        // 回答用的就是写进去的这一行
        assertThat(result.row()).isSameAs(inserted);
    }

    @Test
    void closingInstantAndLater_are409Closed_andNothingIsWritten() {
        // 截止时间不含：正好到截止那一刻已经不收
        assertConflict(() -> at(CLOSES).register(USER_ID, DROP_ID, SKU_A), "REGISTRATION_CLOSED");
        assertConflict(() -> at(CLOSES.plusSeconds(30)).register(USER_ID, DROP_ID, SKU_A), "REGISTRATION_CLOSED");
        verify(registrationMapper, never()).insert(any(Registration.class));
    }

    @Test
    void drawnDrop_is409Closed_evenInsideTheWindow() {
        drop.setStatus(DropStatus.DRAWN);
        assertConflict(() -> at(OPENS.plusMinutes(1)).register(USER_ID, DROP_ID, SKU_A), "REGISTRATION_CLOSED");
    }

    @Test
    void acceptedTime_isCutToMilliseconds_soItCannotRoundUpOntoTheDeadline() {
        // 截止前 1 纳秒：不截的话，存进 DATETIME(3) 会四舍五入成正好截止那一刻
        SyncDbRegistrationService.Result result = at(CLOSES.minusNanos(1)).register(USER_ID, DROP_ID, SKU_A);

        assertThat(result.status()).isEqualTo(RegistrationStatus.REGISTERED);
        assertThat(insertedRow().getAcceptedAt()).isEqualTo(CLOSES.minusNanos(1_000_000));
    }

    // ---------- 资格和款式 ----------

    @Test
    void withoutRealName_is403_andNothingIsWritten() {
        when(userService.require(USER_ID)).thenReturn(user(false));

        assertThatThrownBy(() -> at(OPENS.plusMinutes(1)).register(USER_ID, DROP_ID, SKU_A))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("REAL_NAME_REQUIRED");
                });
        verify(registrationMapper, never()).insert(any(Registration.class));
    }

    @Test
    void eligibility_isCheckedBeforeThePhase() {
        when(userService.require(USER_ID)).thenReturn(user(false));

        // 已经截止了，没实名的人看到的还是 403
        assertThatThrownBy(() -> at(CLOSES.plusMinutes(1)).register(USER_ID, DROP_ID, SKU_A))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.code()).isEqualTo("REAL_NAME_REQUIRED"));
    }

    @Test
    void skuOfAnotherDrop_is400() {
        assertThatThrownBy(() -> at(OPENS.plusMinutes(1)).register(USER_ID, DROP_ID, 999))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.code()).isEqualTo("SKU_NOT_IN_DROP");
                });
        verify(registrationMapper, never()).insert(any(Registration.class));
    }

    // ---------- 重复登记 ----------

    @Test
    void duplicateKey_sameSku_isAlreadyRegistered_withTheRowFromTheDatabase() {
        Registration existing = row(SKU_A, OPENS.plusMinutes(5));
        when(registrationMapper.insert(any(Registration.class))).thenThrow(new DuplicateKeyException("uk"));
        when(registrationMapper.findOne(DROP_ID, USER_ID)).thenReturn(existing);

        SyncDbRegistrationService.Result result = at(OPENS.plusMinutes(30)).register(USER_ID, DROP_ID, SKU_A);

        assertThat(result.status()).isEqualTo(RegistrationStatus.ALREADY_REGISTERED);
        // 受理时间是第一次的，不是这一次的
        assertThat(result.row()).isSameAs(existing);
        assertThat(result.row().getAcceptedAt()).isEqualTo(OPENS.plusMinutes(5));
    }

    @Test
    void duplicateKey_otherSku_is409SkuLocked_namingTheFirstSku() {
        when(registrationMapper.insert(any(Registration.class))).thenThrow(new DuplicateKeyException("uk"));
        when(registrationMapper.findOne(DROP_ID, USER_ID)).thenReturn(row(SKU_A, OPENS.plusMinutes(5)));

        assertThatThrownBy(() -> at(OPENS.plusMinutes(30)).register(USER_ID, DROP_ID, SKU_B))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.code()).isEqualTo("REGISTRATION_SKU_LOCKED");
                    assertThat(e.getMessage()).contains("已经选了「常规款」");
                    assertThat(e.properties()).containsEntry("skuId", SKU_A).containsEntry("skuName", "常规款");
                });
    }

    @Test
    void duplicateKey_otherSku_whoseNameIsUnknown_fallsBackToTheId() {
        when(registrationMapper.insert(any(Registration.class))).thenThrow(new DuplicateKeyException("uk"));
        // 库里那一行的款式不在这场发售现在的款式里（只有手工改库才会这样）：提示退回写 id，不带 skuName
        when(registrationMapper.findOne(DROP_ID, USER_ID)).thenReturn(row(69, OPENS.plusMinutes(5)));

        assertThatThrownBy(() -> at(OPENS.plusMinutes(30)).register(USER_ID, DROP_ID, SKU_B))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.getMessage()).contains("已经选了款式 69");
                    assertThat(e.properties()).containsEntry("skuId", 69L).doesNotContainKey("skuName");
                });
    }

    // ---------- 我的登记 ----------

    @Test
    void findMine_isRegistered_onlyWhenTheRowIsInTheDatabase() {
        SyncDbRegistrationService service = at(OPENS.plusMinutes(30));

        SyncDbRegistrationService.MyRegistration none = service.findMine(USER_ID, DROP_ID);
        assertThat(none.status()).isEqualTo(RegistrationStatus.NOT_REGISTERED);
        assertThat(none.skuId()).isNull();
        assertThat(none.verifying()).isFalse();

        when(registrationMapper.findOne(DROP_ID, USER_ID)).thenReturn(row(SKU_A, OPENS.plusMinutes(5)));
        SyncDbRegistrationService.MyRegistration mine = service.findMine(USER_ID, DROP_ID);
        assertThat(mine.status()).isEqualTo(RegistrationStatus.REGISTERED);
        assertThat(mine.skuId()).isEqualTo(SKU_A);
        assertThat(mine.acceptedAt()).isEqualTo(OPENS.plusMinutes(5));
        assertThat(mine.verifying()).isFalse();
    }

    // ---------- 工具 ----------

    private static DropSku sku(long id, String name) {
        DropSku sku = DropSku.of(DROP_ID, name, 100);
        sku.setId(id);
        return sku;
    }

    /** 时钟停在 now 的服务。 */
    private SyncDbRegistrationService at(LocalDateTime now) {
        Clock clock = Clock.fixed(now.atZone(ZONE).toInstant(), ZONE);
        return new SyncDbRegistrationService(dropQueryService, skuMapper, userService, SKINS, registrationMapper,
                clock);
    }

    private Registration insertedRow() {
        ArgumentCaptor<Registration> captor = ArgumentCaptor.forClass(Registration.class);
        verify(registrationMapper).insert(captor.capture());
        return captor.getValue();
    }

    private static Registration row(long skuId, LocalDateTime acceptedAt) {
        Registration r = Registration.of(DROP_ID, USER_ID, skuId, acceptedAt);
        r.setId(1L);
        return r;
    }

    private static User user(boolean realNameVerified) {
        User u = new User();
        u.setId(USER_ID);
        u.setRole(UserRole.USER);
        u.setRealNameHash(realNameVerified ? "ab".repeat(32) : null);
        return u;
    }

    private static void assertConflict(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.code()).isEqualTo(code);
        });
    }
}
