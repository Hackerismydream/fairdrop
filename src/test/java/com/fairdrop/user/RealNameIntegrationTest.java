package com.fairdrop.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestData;
import java.time.Clock;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** 实名绑定 + 潮玩资格规则（未实名不能登记，实名后可以）。 */
class RealNameIntegrationTest extends IntegrationTestBase {

    @Autowired
    private DropMapper dropMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private Clock clock;

    private long openDropId;
    private long draftDropId;

    @BeforeEach
    void createDrops() {
        openDropId = insertDrop(DropStatus.PUBLISHED, "trendy-toy");
        draftDropId = insertDrop(DropStatus.DRAFT, "trendy-toy");
    }

    @Test
    void unverifiedUser_isNotEligible_verifiedUserIs() throws Exception {
        String phone = TestData.randomPhone();
        String token = login(phone);

        mvc.perform(bearer(get("/api/drops/" + openDropId + "/eligibility"), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.reasonCode").value("REAL_NAME_REQUIRED"));

        String idNumber = TestData.randomIdNumber();
        bindRealName(token, idNumber)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.realNameVerified").value(true));

        mvc.perform(bearer(get("/api/drops/" + openDropId + "/eligibility"), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.skin").value("trendy-toy"));

        // 库里只有 64 位十六进制的 HMAC，没有证件号明文
        User user = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
        assertThat(user.getRealNameHash()).matches("[0-9a-f]{64}").doesNotContain(idNumber);
        assertThat(user.getRealNameVerifiedAt()).isNotNull();
    }

    @Test
    void oneAccountOneId_oneIdOneAccount() throws Exception {
        String idNumber = TestData.randomIdNumber();
        String first = login(TestData.randomPhone());
        String second = login(TestData.randomPhone());

        bindRealName(first, idNumber).andExpect(status().isOk());
        bindRealName(first, TestData.randomIdNumber())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REAL_NAME_ALREADY_VERIFIED"));
        bindRealName(second, idNumber)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ID_NUMBER_ALREADY_BOUND"));
    }

    @Test
    void invalidIdNumber_isRejected_withoutEchoingIt() throws Exception {
        String token = login(TestData.randomPhone());
        String valid = TestData.randomIdNumber();
        char wrongCheck = valid.charAt(17) == '1' ? '2' : '1';
        String invalid = valid.substring(0, 17) + wrongCheck;

        String body = bindRealName(token, invalid)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ID_NUMBER_INVALID"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(invalid);
    }

    @Test
    void eligibility_ofDraftOrMissingDrop_is404() throws Exception {
        String token = login(TestData.randomPhone());
        mvc.perform(bearer(get("/api/drops/" + draftDropId + "/eligibility"), token))
                .andExpect(status().isNotFound());
        mvc.perform(bearer(get("/api/drops/999999999/eligibility"), token))
                .andExpect(status().isNotFound());
    }

    @Test
    void eligibility_requiresLogin() throws Exception {
        mvc.perform(get("/api/drops/" + openDropId + "/eligibility")).andExpect(status().isUnauthorized());
    }

    private org.springframework.test.web.servlet.ResultActions bindRealName(String token, String idNumber)
            throws Exception {
        return mvc.perform(bearer(post("/api/users/me/real-name"), token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"realName\":\"测试用户\",\"idNumber\":\"" + idNumber + "\"}"));
    }

    private long insertDrop(DropStatus status, String skin) {
        LocalDateTime now = LocalDateTime.now(clock);
        Drop drop = new Drop();
        drop.setTitle("测试发售");
        drop.setSkin(skin);
        drop.setOpensAt(now.minusHours(1));
        drop.setClosesAt(now.plusHours(1));
        drop.setDrawAt(now.plusHours(2));
        drop.setPaymentWindowMinutes(30);
        drop.setStatus(status);
        dropMapper.insert(drop);
        return drop.getId();
    }
}
