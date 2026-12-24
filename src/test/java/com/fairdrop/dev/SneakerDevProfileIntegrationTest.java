package com.fairdrop.dev;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.support.DisposableTestInstance;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

@Tag("integration")
@ContextConfiguration(initializers = DisposableTestInstance.Guard.class)
@SpringBootTest(properties = "fairdrop.skin=sneaker")
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "test"})
@DirtiesContext
class SneakerDevProfileIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void sneakerSeed_isOpenWithBothSizes() throws Exception {
        mvc.perform(get("/api/skin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skin").value("sneaker"));

        mvc.perform(get("/api/drops"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.drops[0].skin").value("sneaker"))
                .andExpect(jsonPath("$.drops[0].phase").value("OPEN"))
                .andExpect(jsonPath("$.drops[0].title").value("【示例】限量球鞋 首发登记"))
                .andExpect(jsonPath("$.drops[0].skus.length()").value(2))
                .andExpect(jsonPath("$.drops[0].skus[0].name").value("42 码"))
                .andExpect(jsonPath("$.drops[0].skus[0].totalQuota").value(2))
                .andExpect(jsonPath("$.drops[0].skus[0].priceCents").value(69900))
                .andExpect(jsonPath("$.drops[0].skus[1].name").value("43 码"))
                .andExpect(jsonPath("$.drops[0].skus[1].totalQuota").value(3))
                .andExpect(jsonPath("$.drops[0].skus[1].priceCents").value(69900));
    }
}
