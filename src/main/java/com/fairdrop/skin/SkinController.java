package com.fairdrop.skin;

import com.fairdrop.auth.PublicApi;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前外壳，公开。前端按它选文案和主题（web/src/skins/），不用在前端再配一遍。
 *
 * <p>只回外壳 id。每场发售的 skin 字段本来就是公开的，这里没有多暴露什么；
 * 发售列表为空时前端也能知道当前外壳。
 */
@RestController
@RequestMapping("/api/skin")
public class SkinController {

    private final SkinRegistry skins;

    public SkinController(SkinRegistry skins) {
        this.skins = skins;
    }

    @PublicApi
    @GetMapping
    public SkinView current() {
        return new SkinView(skins.activeSkin());
    }

    public record SkinView(String skin) {
    }
}
