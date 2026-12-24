package com.fairdrop.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.support.AdminApiTestBase;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** 门店管理接口：增改查、分页和模糊查、停用和启用、校验失败 400、权限 401 / 403。 */
class AdminStoreIntegrationTest extends AdminApiTestBase {

    private static final String STORES = "/api/admin/stores";

    @Autowired
    private ObjectMapper json;

    private String admin;

    @BeforeEach
    void setUp() {
        admin = adminToken();
    }

    @Test
    void create_returns201_andCanBeFetchedById() throws Exception {
        String name = uniqueName("新建");
        long id = createStore(name);

        mvc.perform(bearer(get(STORES + "/" + id), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.x").value(121.47))
                .andExpect(jsonPath("$.y").value(31.23))
                .andExpect(jsonPath("$.openTime").value("10:00:00"))
                .andExpect(jsonPath("$.closeTime").value("22:00:00"))
                .andExpect(jsonPath("$.enabled").value(true));
    }

    @Test
    void update_overwritesFields_andKeepsEnabledState() throws Exception {
        long id = createStore(uniqueName("改前"));
        mvc.perform(bearer(post(STORES + "/" + id + "/disable"), admin)).andExpect(status().isOk());

        Map<String, Object> body = validStore(uniqueName("改后"));
        body.put("address", "上海市黄浦区（改过的测试地址）");
        body.put("openTime", "09:30");
        mvc.perform(bearer(put(STORES + "/" + id), admin).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(body.get("name")))
                .andExpect(jsonPath("$.address").value("上海市黄浦区（改过的测试地址）"))
                .andExpect(jsonPath("$.openTime").value("09:30:00"))
                // 修改不碰启用状态，停用要走单独的接口
                .andExpect(jsonPath("$.enabled").value(false));
    }

    @Test
    void list_pagesAndFiltersByName() throws Exception {
        String keyword = uniqueName("分页");
        long a = createStore(keyword + "-A");
        long b = createStore(keyword + "-B");
        long c = createStore(keyword + "-C");
        createStore(uniqueName("不相关"));

        mvc.perform(bearer(get(STORES).param("name", keyword).param("size", "2"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(a))
                .andExpect(jsonPath("$.items[1].id").value(b));
        mvc.perform(bearer(get(STORES).param("name", keyword).param("size", "2").param("page", "2"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(c));
    }

    @Test
    void list_treatsLikeWildcardsInKeywordAsPlainText() throws Exception {
        String keyword = uniqueName("通配");
        createStore(keyword + "-A");
        long underscore = createStore(keyword + "_B");

        // 不转义的话，_ 匹配任意一个字符，两家都会查出来
        mvc.perform(bearer(get(STORES).param("name", keyword + "_"), admin))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(underscore));
        mvc.perform(bearer(get(STORES).param("name", keyword + "%"), admin))
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void disable_hidesStoreFromPublicList_andEnableBringsItBack() throws Exception {
        long id = createStore(uniqueName("停用"));
        mvc.perform(get("/api/stores")).andExpect(jsonPath("$[*].id").value(hasItem((int) id)));

        mvc.perform(bearer(post(STORES + "/" + id + "/disable"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        // 重复停用结果一样
        mvc.perform(bearer(post(STORES + "/" + id + "/disable"), admin)).andExpect(status().isOk());
        mvc.perform(get("/api/stores")).andExpect(jsonPath("$[*].id").value(not(hasItem((int) id))));
        // 管理端照样查得到
        mvc.perform(bearer(get(STORES + "/" + id), admin)).andExpect(jsonPath("$.enabled").value(false));

        mvc.perform(bearer(post(STORES + "/" + id + "/enable"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
        mvc.perform(get("/api/stores")).andExpect(jsonPath("$[*].id").value(hasItem((int) id)));
    }

    @Test
    void duplicateName_gets409_onCreateAndOnUpdate() throws Exception {
        String taken = uniqueName("重名");
        createStore(taken);
        long other = createStore(uniqueName("另一家"));

        mvc.perform(bearer(post(STORES), admin).contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(validStore(taken))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STORE_NAME_TAKEN"));
        mvc.perform(bearer(put(STORES + "/" + other), admin).contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(validStore(taken))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STORE_NAME_TAKEN"));
    }

    @Test
    void missingStore_gets404() throws Exception {
        String body = toJson(validStore(uniqueName("不存在")));
        mvc.perform(bearer(get(STORES + "/99999999"), admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STORE_NOT_FOUND"));
        mvc.perform(bearer(put(STORES + "/99999999"), admin).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STORE_NOT_FOUND"));
        mvc.perform(bearer(post(STORES + "/99999999/disable"), admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STORE_NOT_FOUND"));
    }

    static Stream<Arguments> invalidBodies() {
        return Stream.of(
                invalid("名称为空", "name", b -> b.put("name", "  ")),
                invalid("名称超过 64 个字", "name", b -> b.put("name", "店".repeat(65))),
                invalid("经度超出范围", "x", b -> b.put("x", 180.5)),
                invalid("纬度超出 GEO 范围", "y", b -> b.put("y", 86.0)),
                invalid("没有地址", "address", b -> b.remove("address")),
                invalid("没有营业开始时间", "openTime", b -> b.remove("openTime")),
                invalid("营业开始晚于结束", "openTimeBeforeCloseTime", b -> b.put("openTime", "23:00")),
                invalid("营业开始等于结束", "openTimeBeforeCloseTime", b -> b.put("openTime", "22:00")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidBodies")
    void invalidBody_gets400_withFieldName(Consumer<Map<String, Object>> breakIt, String field) throws Exception {
        Map<String, Object> body = validStore(uniqueName("校验"));
        breakIt.accept(body);
        mvc.perform(bearer(post(STORES), admin).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.errors[*].field").value(hasItem(field)));
    }

    @ParameterizedTest
    @MethodSource("invalidPaging")
    void invalidPaging_gets400(String param, String value) throws Exception {
        mvc.perform(bearer(get(STORES).param(param, value), admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value(param));
    }

    static Stream<Arguments> invalidPaging() {
        return Stream.of(Arguments.of("page", "0"), Arguments.of("size", "0"), Arguments.of("size", "101"));
    }

    static Stream<Arguments> adminEndpoints() {
        return Stream.of(
                Arguments.of("GET", STORES),
                Arguments.of("GET", STORES + "/1"),
                Arguments.of("POST", STORES),
                Arguments.of("PUT", STORES + "/1"),
                Arguments.of("POST", STORES + "/1/disable"),
                Arguments.of("POST", STORES + "/1/enable"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("adminEndpoints")
    void anonymous_gets401(String method, String path) throws Exception {
        mvc.perform(request(method, path, toJson(validStore(uniqueName("权限")))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("adminEndpoints")
    void normalUser_gets403(String method, String path) throws Exception {
        mvc.perform(bearer(request(method, path, toJson(validStore(uniqueName("权限")))), userToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    // ---------- 工具 ----------

    private long createStore(String name) throws Exception {
        String body = mvc.perform(bearer(post(STORES), admin).contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(validStore(name))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.enabled").value(true))
                .andReturn().getResponse().getContentAsString();
        Number id = JsonPath.read(body, "$.id");
        assertThat(id.longValue()).isPositive();
        return id.longValue();
    }

    private static Map<String, Object> validStore(String name) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("x", 121.47);
        body.put("y", 31.23);
        body.put("address", "上海市（测试地址）");
        body.put("openTime", "10:00");
        body.put("closeTime", "22:00");
        return body;
    }

    private String toJson(Object value) throws Exception {
        return json.writeValueAsString(value);
    }

    /** 门店名唯一，每个测试用不同的名字，重复跑也不会撞上。 */
    private static String uniqueName(String prefix) {
        return "测试" + prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Arguments invalid(String description, String field, Consumer<Map<String, Object>> breakIt) {
        return Arguments.of(Named.of(description, breakIt), field);
    }
}
