package com.fairdrop.drop;

import com.fairdrop.auth.PublicApi;
import com.fairdrop.auth.UserContext;
import com.fairdrop.skin.EligibilityResult;
import com.fairdrop.skin.Registrant;
import com.fairdrop.skin.SkinRegistry;
import com.fairdrop.user.User;
import com.fairdrop.user.UserService;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/drops")
public class DropController {

    private final DropQueryService dropQueryService;
    private final UserService userService;
    private final SkinRegistry skins;

    public DropController(DropQueryService dropQueryService, UserService userService, SkinRegistry skins) {
        this.dropQueryService = dropQueryService;
        this.userService = userService;
        this.skins = skins;
    }

    /** 发售列表，公开。带上服务端时间，前端倒计时以它为准，不信本机时钟。 */
    @PublicApi
    @GetMapping
    public DropListView list() {
        return new DropListView(dropQueryService.now(), dropQueryService.listVisible());
    }

    public record Detail(LocalDateTime serverTime, DropView drop) {}

    @PublicApi
    @GetMapping("/{dropId}")
    public Detail detail(@PathVariable long dropId) {
        return new Detail(dropQueryService.now(), dropQueryService.viewVisible(dropId));
    }

    /**
     * 我能不能登记这场发售（要登录）。只问当前外壳的资格规则，不看是否在登记期、是否已登记。
     * 登记接口见 RegistrationController。
     */
    @GetMapping("/{dropId}/eligibility")
    public EligibilityView eligibility(@PathVariable long dropId) {
        Drop drop = dropQueryService.requireVisible(dropId);
        User user = userService.require(UserContext.require().id());
        EligibilityResult result = skins.eligibility()
                .check(new Registrant(user.getId(), user.realNameVerified()), drop);
        return new EligibilityView(drop.getId(), drop.getSkin(), result.eligible(), result.reasonCode(),
                result.message());
    }

    public record DropListView(LocalDateTime serverTime, List<DropView> drops) {
    }

    public record EligibilityView(Long dropId, String skin, boolean eligible, String reasonCode, String message) {
    }
}
