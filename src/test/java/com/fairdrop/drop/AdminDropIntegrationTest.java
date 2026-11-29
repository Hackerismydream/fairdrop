package com.fairdrop.drop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.registration.RegistrationKeys;
import com.fairdrop.support.AdminApiTestBase;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;

/**
 * 发售管理接口：草稿的增改查、发布（含并发发布）、取消、分页、校验失败 400、权限 401 / 403，
 * 以及事务：款式写入失败时发售也不落库。
 */
class AdminDropIntegrationTest extends AdminApiTestBase {

    private static final String DROPS = "/api/admin/drops";

    @Autowired
    private ObjectMapper json;
    @Autowired
    private Clock clock;
    @Autowired
    private DropMapper dropMapper;
    @Autowired
    private DropSkuMapper skuMapper;
    @LocalServerPort
    private int port;

    private String admin;
    /** 取整到秒：库里是 DATETIME(3)，比较往返前后的时间时不用操心小数位。 */
    private LocalDateTime now;

    @BeforeEach
    void setUp() {
        admin = adminToken();
        now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    // ---------- 草稿 ----------

    @Test
    void createDraft_returns201_withSkus_andIsHiddenFromUsers() throws Exception {
        Map<String, Object> body = validDraft(uniqueTitle("新建"));
        String response = mvc.perform(bearer(post(DROPS), admin).contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value(body.get("title")))
                .andExpect(jsonPath("$.skin").value("trendy-toy"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.phase").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.paymentWindowMinutes").value(30))
                .andExpect(jsonPath("$.skus.length()").value(2))
                .andExpect(jsonPath("$.skus[0].name").value("常规款"))
                .andExpect(jsonPath("$.skus[0].totalQuota").value(300))
                .andExpect(jsonPath("$.skus[1].name").value("限定款"))
                .andReturn().getResponse().getContentAsString();
        long id = idOf(response);
        assertThat(LocalDateTime.parse(JsonPath.read(response, "$.opensAt"))).isEqualTo(body.get("opensAt"));

        mvc.perform(bearer(get(DROPS + "/" + id), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.skus.length()").value(2));
        // 草稿用户看不到
        mvc.perform(get("/api/drops")).andExpect(jsonPath("$.drops[*].id").value(not(hasItem((int) id))));
    }

    @Test
    void updateDraft_overwritesFields_andReplacesSkus() throws Exception {
        long id = createDraft(validDraft(uniqueTitle("改前")));

        Map<String, Object> body = validDraft(uniqueTitle("改后"));
        body.put("closesAt", now.plusDays(3));
        body.put("drawAt", now.plusDays(3).plusHours(2));
        body.put("paymentWindowMinutes", 60);
        body.put("skus", List.of(sku("唯一款", 50)));
        mvc.perform(bearer(put(DROPS + "/" + id), admin).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value(body.get("title")))
                .andExpect(jsonPath("$.paymentWindowMinutes").value(60))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.skus.length()").value(1))
                .andExpect(jsonPath("$.skus[0].name").value("唯一款"))
                .andExpect(jsonPath("$.skus[0].totalQuota").value(50));

        Drop saved = dropMapper.selectById(id);
        assertThat(saved.getClosesAt()).isEqualTo(now.plusDays(3));
        assertThat(skuMapper.selectByDropId(id)).extracting(DropSku::getName).containsExactly("唯一款");
    }

    @Test
    void list_pagesNewestFirst_andFiltersByStatus() throws Exception {
        long a = createDraft(validDraft(uniqueTitle("分页 A")));
        long b = createDraft(validDraft(uniqueTitle("分页 B")));
        long c = createDraft(validDraft(uniqueTitle("分页 C")));
        publish(c);

        mvc.perform(bearer(get(DROPS).param("status", "DRAFT").param("size", "1"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(b));
        mvc.perform(bearer(get(DROPS).param("status", "DRAFT").param("size", "1").param("page", "2"), admin))
                .andExpect(jsonPath("$.items[0].id").value(a));
        mvc.perform(bearer(get(DROPS).param("status", "PUBLISHED"), admin))
                .andExpect(jsonPath("$.items[0].id").value(c))
                .andExpect(jsonPath("$.items[*].status").value(everyItem(is("PUBLISHED"))));
        // 不带 status：所有状态，新建的在前，款式也一起返回
        mvc.perform(bearer(get(DROPS).param("size", "3"), admin))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) c, (int) b, (int) a)))
                .andExpect(jsonPath("$.items[0].skus.length()").value(2));
    }

    // ---------- 发布 ----------

    @Test
    void publish_movesToPublished_warmsWindow_andShowsToUsers() throws Exception {
        Map<String, Object> body = validDraft(uniqueTitle("发布"));
        // 已经开放：发布后马上是「登记中」
        body.put("opensAt", now.minusMinutes(1));
        long id = createDraft(body);

        mvc.perform(bearer(post(DROPS + "/" + id + "/publish"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.phase").value("OPEN"));

        // 沿用登记链路的预热：窗口按库里的开放、截止时间写进 Redis
        Map<Object, Object> window = redis.opsForHash().entries(RegistrationKeys.window(id));
        assertThat(window.get("opensAtMs")).isEqualTo(Long.toString(epochMillis(now.minusMinutes(1))));
        assertThat(window.get("closesAtMs")).isEqualTo(Long.toString(epochMillis((LocalDateTime) body.get("closesAt"))));
        mvc.perform(get("/api/drops")).andExpect(jsonPath("$.drops[*].id").value(hasItem((int) id)));
    }

    @Test
    void publish_concurrently_onlyOneSucceeds() throws Exception {
        long id = createDraft(validDraft(uniqueTitle("并发发布")));
        int threads = 10;
        HttpClient http = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + DROPS + "/" + id + "/publish"))
                .header("Authorization", "Bearer " + admin)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return http.send(request, HttpResponse.BodyHandlers.ofString());
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<HttpResponse<String>> f : futures) {
                HttpResponse<String> response = f.get();
                statuses.add(response.statusCode());
                if (response.statusCode() == 409) {
                    assertThat(JsonPath.<String>read(response.body(), "$.code")).isEqualTo("DROP_NOT_DRAFT");
                }
            }
            assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
            assertThat(statuses).filteredOn(s -> s == 409).hasSize(threads - 1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(dropMapper.selectById(id).getStatus()).isEqualTo(DropStatus.PUBLISHED);
    }

    @Test
    void publishedDrop_cannotBeEdited() throws Exception {
        long id = createDraft(validDraft(uniqueTitle("发布后改")));
        publish(id);
        LocalDateTime closesAt = dropMapper.selectById(id).getClosesAt();

        Map<String, Object> body = validDraft(uniqueTitle("发布后改"));
        body.put("closesAt", now.plusDays(30));
        body.put("drawAt", now.plusDays(31));
        mvc.perform(bearer(put(DROPS + "/" + id), admin).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DROP_NOT_DRAFT"));
        assertThat(dropMapper.selectById(id).getClosesAt()).isEqualTo(closesAt);
    }

    @Test
    void publish_rejectsDraftWithoutSkus_andKeepsItDraft() throws Exception {
        Map<String, Object> body = validDraft(uniqueTitle("没有款式"));
        body.put("skus", List.of());
        long id = createDraft(body);

        mvc.perform(bearer(post(DROPS + "/" + id + "/publish"), admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DROP_SKUS_EMPTY"));
        // 条件更新已经把状态改成了 PUBLISHED，检查不过，整个事务回滚
        assertThat(dropMapper.selectById(id).getStatus()).isEqualTo(DropStatus.DRAFT);
        assertThat(redis.hasKey(RegistrationKeys.window(id))).isFalse();
    }

    @Test
    void publish_rejectsDraftWhoseDeadlineHasPassed() throws Exception {
        Map<String, Object> body = validDraft(uniqueTitle("已经截止"));
        body.put("opensAt", now.minusHours(2));
        body.put("closesAt", now.minusHours(1));
        body.put("drawAt", now.minusMinutes(30));
        long id = createDraft(body);

        mvc.perform(bearer(post(DROPS + "/" + id + "/publish"), admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DROP_ALREADY_CLOSED"));
        assertThat(dropMapper.selectById(id).getStatus()).isEqualTo(DropStatus.DRAFT);
    }

    // ---------- 取消 ----------

    @Test
    void cancel_draft_thenItCanNeitherBePublishedNorCancelledAgain() throws Exception {
        long id = createDraft(validDraft(uniqueTitle("取消草稿")));

        mvc.perform(bearer(post(DROPS + "/" + id + "/cancel"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(bearer(post(DROPS + "/" + id + "/cancel"), admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DROP_NOT_CANCELLABLE"));
        mvc.perform(bearer(post(DROPS + "/" + id + "/publish"), admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DROP_NOT_DRAFT"));
    }

    @Test
    void cancel_publishedDrop_hidesItAndStopsRegistration() throws Exception {
        Map<String, Object> body = validDraft(uniqueTitle("取消已发布"));
        body.put("opensAt", now.minusMinutes(1));
        long id = createDraft(body);
        long skuId = skuMapper.selectByDropId(id).get(0).getId();
        publish(id);

        mvc.perform(bearer(post(DROPS + "/" + id + "/cancel"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.phase").value("UNAVAILABLE"));
        mvc.perform(get("/api/drops")).andExpect(jsonPath("$.drops[*].id").value(not(hasItem((int) id))));
        // 登记接口先按库里的状态判断，没走到 Redis 就是 404：取消不用动 Redis 里预热过的窗口
        mvc.perform(bearer(post("/api/drops/" + id + "/registrations"), userToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"skuId\":" + skuId + "}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DROP_NOT_FOUND"));
    }

    // ---------- 事务 ----------

    @Test
    void createDraft_whenSkuInsertFails_leavesNoDropBehind() throws Exception {
        String title = uniqueTitle("款式写入失败");
        String skuName = "重复款-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> body = validDraft(title);
        body.put("skus", List.of(sku(skuName, 10), sku(skuName, 20)));
        long before = createDraft(validDraft(uniqueTitle("之前")));

        mvc.perform(bearer(post(DROPS), admin).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DROP_SKU_NAME_DUPLICATE"));

        assertThat(dropMapper.selectCount(new LambdaQueryWrapper<Drop>().eq(Drop::getTitle, title))).isZero();
        assertThat(skuMapper.selectCount(new LambdaQueryWrapper<DropSku>().eq(DropSku::getName, skuName))).isZero();
        // 失败的那次确实插入过发售，用掉了一个自增 id，只是跟着款式一起回滚了
        long after = createDraft(validDraft(uniqueTitle("之后")));
        assertThat(after - before).isEqualTo(2);
    }

    @Test
    void updateDraft_whenSkuInsertFails_keepsOldDraftAndSkus() throws Exception {
        String title = uniqueTitle("改草稿失败");
        long id = createDraft(validDraft(title));

        Map<String, Object> body = validDraft(uniqueTitle("不该生效"));
        body.put("skus", List.of(sku("同名", 1), sku("同名", 2)));
        mvc.perform(bearer(put(DROPS + "/" + id), admin).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DROP_SKU_NAME_DUPLICATE"));

        // 改基本信息、删旧款式都已经执行过，跟着一起回滚
        assertThat(dropMapper.selectById(id).getTitle()).isEqualTo(title);
        assertThat(skuMapper.selectByDropId(id)).extracting(DropSku::getName).containsExactly("常规款", "限定款");
    }

    // ---------- 404、400、权限 ----------

    @Test
    void missingDrop_gets404() throws Exception {
        String body = toJson(validDraft(uniqueTitle("不存在")));
        for (var request : List.of(get(DROPS + "/99999999"),
                put(DROPS + "/99999999").contentType(MediaType.APPLICATION_JSON).content(body),
                post(DROPS + "/99999999/publish"),
                post(DROPS + "/99999999/cancel"))) {
            mvc.perform(bearer(request, admin))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("DROP_NOT_FOUND"));
        }
    }

    static Stream<Arguments> invalidBodies() {
        return Stream.of(
                invalid("标题为空", "title", b -> b.put("title", " ")),
                invalid("没有开放时间", "opensAt", b -> b.remove("opensAt")),
                invalid("截止早于开放", "opensAtBeforeClosesAt",
                        b -> b.put("closesAt", ((LocalDateTime) b.get("opensAt")).minusMinutes(1))),
                invalid("截止等于开放", "opensAtBeforeClosesAt", b -> b.put("closesAt", b.get("opensAt"))),
                invalid("抽签早于截止", "drawAtNotBeforeClosesAt",
                        b -> b.put("drawAt", ((LocalDateTime) b.get("closesAt")).minusMinutes(1))),
                invalid("付款窗口为 0", "paymentWindowMinutes", b -> b.put("paymentWindowMinutes", 0)),
                invalid("付款窗口超过一天", "paymentWindowMinutes", b -> b.put("paymentWindowMinutes", 1441)),
                invalid("省略款式列表", "skus", b -> b.remove("skus")),
                invalid("款式名为空", "skus[0].name", b -> b.put("skus", List.of(sku("", 10)))),
                invalid("名额为 0", "skus[1].totalQuota", b -> b.put("skus", List.of(sku("A", 1), sku("B", 0)))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidBodies")
    void invalidBody_gets400_withFieldName(Consumer<Map<String, Object>> breakIt, String field) throws Exception {
        Map<String, Object> body = validDraft(uniqueTitle("校验"));
        breakIt.accept(body);
        mvc.perform(bearer(post(DROPS), admin).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.errors[*].field").value(hasItem(field)));
        assertThat(dropMapper.selectCount(new LambdaQueryWrapper<Drop>().eq(Drop::getTitle, body.get("title"))))
                .isZero();
    }

    @Test
    void invalidPaging_gets400() throws Exception {
        mvc.perform(bearer(get(DROPS).param("size", "101"), admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value("size"));
        mvc.perform(bearer(get(DROPS).param("page", "0"), admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("page"));
    }

    static Stream<Arguments> adminEndpoints() {
        return Stream.of(
                Arguments.of("GET", DROPS),
                Arguments.of("GET", DROPS + "/1"),
                Arguments.of("POST", DROPS),
                Arguments.of("PUT", DROPS + "/1"),
                Arguments.of("POST", DROPS + "/1/publish"),
                Arguments.of("POST", DROPS + "/1/cancel"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("adminEndpoints")
    void anonymous_gets401(String method, String path) throws Exception {
        mvc.perform(request(method, path, toJson(validDraft(uniqueTitle("权限")))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("adminEndpoints")
    void normalUser_gets403(String method, String path) throws Exception {
        mvc.perform(bearer(request(method, path, toJson(validDraft(uniqueTitle("权限")))), userToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    // ---------- 工具 ----------

    private long createDraft(Map<String, Object> body) throws Exception {
        String response = mvc.perform(bearer(post(DROPS), admin).contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(body)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return idOf(response);
    }

    private void publish(long id) throws Exception {
        mvc.perform(bearer(post(DROPS + "/" + id + "/publish"), admin)).andExpect(status().isOk());
    }

    /** 一份合法的草稿：10 分钟后开放，开放 1 天，截止 1 小时后抽签，两个款式。 */
    private Map<String, Object> validDraft(String title) {
        LocalDateTime opensAt = now.plusMinutes(10);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("opensAt", opensAt);
        body.put("closesAt", opensAt.plusDays(1));
        body.put("drawAt", opensAt.plusDays(1).plusHours(1));
        body.put("paymentWindowMinutes", 30);
        body.put("skus", List.of(sku("常规款", 300), sku("限定款", 30)));
        return body;
    }

    private static Map<String, Object> sku(String name, int totalQuota) {
        return Map.of("name", name, "totalQuota", totalQuota);
    }

    private String toJson(Object value) throws Exception {
        return json.writeValueAsString(value);
    }

    private long epochMillis(LocalDateTime time) {
        return time.atZone(clock.getZone()).toInstant().toEpochMilli();
    }

    private static long idOf(String response) {
        Number id = JsonPath.read(response, "$.id");
        return id.longValue();
    }

    private static String uniqueTitle(String prefix) {
        return "测试 " + prefix + " " + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Arguments invalid(String description, String field, Consumer<Map<String, Object>> breakIt) {
        return Arguments.of(Named.of(description, breakIt), field);
    }
}
