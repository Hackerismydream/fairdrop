package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fairdrop.drop.Drop;
import com.fairdrop.support.SqlRecorder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * GET /api/users/me/registrations：只看库里的行，落库时间新的在前，只列当前外壳的发售（已取消的也列），
 * 最多四条 SQL、不发 COUNT，不返回总数。
 */
class MyRegistrationListIntegrationTest extends RegistrationTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void listsOwnRowsNewestFirst_currentSkinOnly_includingCancelled_inFourStatements() throws Exception {
        TestUser user = verifiedUser();
        LocalDateTime base = LocalDateTime.now(clock).minusHours(1).truncatedTo(ChronoUnit.MILLIS);
        TestDrop first = openDrop();
        TestDrop second = openDrop();
        TestDrop third = openDrop();
        TestDrop cancelled = openDrop();
        TestDrop otherSkin = openDrop();
        rename(first, "第一场");
        rename(cancelled, "取消的那场");
        dropMapper.cancel(cancelled.id());
        Drop skin = new Drop();
        skin.setId(otherSkin.id());
        skin.setSkin("another-skin");
        dropMapper.updateById(skin);

        insertRow(first, user, 1, base);
        insertRow(second, user, 2, base);
        insertRow(third, user, 3, base);
        insertRow(cancelled, user, 4, base);
        insertRow(otherSkin, user, 5, base);
        insertRow(first, verifiedUser(), 6, base);   // 别人的登记

        SqlRecorder.Recorded<JsonNode> recorded = SqlRecorder.record(() -> page(user, "?page=1&size=2"));
        JsonNode p1 = recorded.result();
        assertThat(ids(p1)).containsExactly(cancelled.id(), third.id());
        assertThat(p1.get("page").asInt()).isEqualTo(1);
        assertThat(p1.get("size").asInt()).isEqualTo(2);
        assertThat(p1.get("hasMore").asBoolean()).isTrue();
        assertThat(p1.has("total")).isFalse();
        assertThat(recorded.sql()).as("%s", recorded.sql()).hasSize(4);
        assertThat(recorded.sql().get(3)).contains("FROM fd_draw ");
        assertThat(recorded.sql()).noneMatch(sql -> sql.toUpperCase().contains("COUNT"));
        assertThat(recorded.sql().get(1)).contains("fd_registration").contains("LIMIT");

        JsonNode c = p1.get("items").get(0);
        assertThat(c.get("dropTitle").asText()).isEqualTo("取消的那场");
        assertThat(c.get("dropStatus").asText()).isEqualTo("CANCELLED");
        assertThat(c.get("phase").asText()).isEqualTo("UNAVAILABLE");
        assertThat(c.get("skuId").asLong()).isEqualTo(cancelled.skuId());
        assertThat(c.get("skuName").asText()).isEqualTo("测试款");
        assertThat(LocalDateTime.parse(c.get("acceptedAt").asText())).isEqualTo(base.plusMinutes(4));
        JsonNode t = p1.get("items").get(1);
        assertThat(t.get("dropStatus").asText()).isEqualTo("PUBLISHED");
        assertThat(t.get("phase").asText()).isEqualTo("OPEN");

        JsonNode p2 = page(user, "?page=2&size=2");
        assertThat(ids(p2)).containsExactly(second.id(), first.id());
        assertThat(p2.get("hasMore").asBoolean()).isFalse();
        assertThat(p2.get("items").get(1).get("dropTitle").asText()).isEqualTo("第一场");

        JsonNode p3 = page(user, "?page=3&size=2");
        assertThat(ids(p3)).isEmpty();
        assertThat(p3.get("hasMore").asBoolean()).isFalse();

        JsonNode defaults = page(user, "");
        assertThat(defaults.get("page").asInt()).isEqualTo(1);
        assertThat(defaults.get("size").asInt()).isEqualTo(20);
        assertThat(ids(defaults)).containsExactly(cancelled.id(), third.id(), second.id(), first.id());
    }

    @Test
    void sameCreatedAt_tiesAreBrokenById_soPagesDoNotOverlap() throws Exception {
        TestUser user = verifiedUser();
        LocalDateTime at = LocalDateTime.now(clock).minusMinutes(5).truncatedTo(ChronoUnit.MILLIS);
        List<Long> inserted = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TestDrop d = openDrop();
            Registration r = Registration.of(d.id(), user.id(), d.skuId(), at);
            r.setCreatedAt(at);
            registrationMapper.insert(r);
            inserted.add(d.id());
        }
        List<Long> seen = new ArrayList<>(ids(page(user, "?page=1&size=2")));
        seen.addAll(ids(page(user, "?page=2&size=2")));
        // 同一毫秒落库的按 id 倒序：后插入的在前
        assertThat(seen).containsExactly(inserted.get(2), inserted.get(1), inserted.get(0));
    }

    @Test
    void noRegistrations_isAnEmptyPage() throws Exception {
        openDrop();
        TestUser user = verifiedUser();
        SqlRecorder.Recorded<JsonNode> recorded = SqlRecorder.record(() -> page(user, ""));
        assertThat(ids(recorded.result())).isEmpty();
        assertThat(recorded.result().get("hasMore").asBoolean()).isFalse();
        // 这一页是空的，不查款式
        assertThat(recorded.sql()).hasSize(2);
    }

    @Test
    void pageAndSizeAreValidated_andLoginIsRequired() throws Exception {
        TestUser user = verifiedUser();
        for (String q : List.of("?size=51", "?size=0", "?page=0")) {
            MockHttpServletResponse r = mvc.perform(bearer(get("/api/users/me/registrations" + q), user.token()))
                    .andReturn().getResponse();
            assertThat(r.getStatus()).as(q).isEqualTo(400);
            assertThat(JSON.readTree(r.getContentAsString()).get("code").asText()).as(q).isEqualTo("INVALID_REQUEST");
        }
        assertThat(page(user, "?size=50").get("size").asInt()).isEqualTo(50);
        assertThat(mvc.perform(get("/api/users/me/registrations")).andReturn().getResponse().getStatus())
                .isEqualTo(401);
    }

    // ---------- 工具 ----------

    private JsonNode page(TestUser user, String query) {
        try {
            MockHttpServletResponse r = mvc.perform(bearer(get("/api/users/me/registrations" + query), user.token()))
                    .andReturn().getResponse();
            assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
            return JSON.readTree(r.getContentAsString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> ids = new ArrayList<>();
        page.get("items").forEach(i -> ids.add(i.get("dropId").asLong()));
        return ids;
    }

    /** 直接插一行登记：受理时间是 base + n 分钟，落库时间再晚 1 秒。 */
    private void insertRow(TestDrop drop, TestUser user, int n, LocalDateTime base) {
        Registration r = Registration.of(drop.id(), user.id(), drop.skuId(), base.plusMinutes(n));
        r.setCreatedAt(base.plusMinutes(n).plusSeconds(1));
        registrationMapper.insert(r);
    }

    private void rename(TestDrop drop, String title) {
        Drop d = new Drop();
        d.setId(drop.id());
        d.setTitle(title);
        dropMapper.updateById(d);
    }
}
