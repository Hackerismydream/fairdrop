package com.fairdrop.user;

import com.fairdrop.auth.UserContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前登录用户。这里的接口都要登录（没有 @PublicApi）。 */
@RestController
@RequestMapping("/api/users/me")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public MeView me() {
        return MeView.of(userService.require(UserContext.require().id()));
    }

    /** 绑定实名。演示用：不接实名核验服务，只检查证件号格式和校验位。 */
    @PostMapping("/real-name")
    public MeView bindRealName(@Valid @RequestBody RealNameRequest request) {
        long userId = UserContext.require().id();
        userService.bindRealName(userId, request.idNumber());
        return MeView.of(userService.require(userId));
    }

    /**
     * @param realName 真实系统会和证件号一起送去核验；这一批只检查非空和长度，不落库
     * @param idNumber 18 位居民身份证号，只用于计算 HMAC
     */
    public record RealNameRequest(
            @NotBlank(message = "姓名不能为空") @Size(max = 32, message = "姓名太长") String realName,
            @NotBlank(message = "证件号不能为空") @Size(max = 32, message = "证件号太长") String idNumber) {

        /** 防止有人把整个请求对象打进日志时带出证件号。 */
        @Override
        public String toString() {
            return "RealNameRequest[realName=***, idNumber=***]";
        }
    }
}
