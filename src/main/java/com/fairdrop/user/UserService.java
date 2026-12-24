package com.fairdrop.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fairdrop.common.BizException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class UserService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String NICKNAME_CHARS = "abcdefghijkmnpqrstuvwxyz23456789";

    private final UserMapper userMapper;
    private final RealNameHasher realNameHasher;
    private final Clock clock;

    public UserService(UserMapper userMapper, RealNameHasher realNameHasher, Clock clock) {
        this.userMapper = userMapper;
        this.realNameHasher = realNameHasher;
        this.clock = clock;
    }

    public Map<String, Long> idsByPhones(Collection<String> phones) {
        if (phones.isEmpty()) return Map.of();
        return userMapper
                .selectList(
                        new LambdaQueryWrapper<User>()
                                .select(User::getId, User::getPhone)
                                .in(User::getPhone, phones))
                .stream()
                .collect(Collectors.toMap(User::getPhone, User::getId));
    }

    public Map<Long, UserBrief> briefs(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return userMapper
                .selectList(
                        new LambdaQueryWrapper<User>()
                                .select(User::getId, User::getNickname, User::getPhone)
                                .in(User::getId, ids))
                .stream()
                .collect(
                        Collectors.toMap(
                                User::getId,
                                u ->
                                        new UserBrief(
                                                u.getId(),
                                                u.getNickname(),
                                                MeView.mask(u.getPhone()))));
    }

    public User findByPhone(String phone) {
        return userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
    }

    /**
     * 按手机号找用户，没有就注册一个普通用户。
     * 同一个新手机号并发登录时，两边都可能走到 insert，输的一方撞唯一索引，回头再查一次即可。
     */
    public User findOrCreateByPhone(String phone) {
        User existing = findByPhone(phone);
        if (existing != null) {
            return existing;
        }
        User user = new User();
        user.setPhone(phone);
        user.setNickname(randomNickname());
        user.setRole(UserRole.USER);
        try {
            userMapper.insert(user);
            return user;
        } catch (DuplicateKeyException e) {
            return findByPhone(phone);
        }
    }

    public User require(long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw BizException.unauthorized("账号不存在，请重新登录");
        }
        return user;
    }

    /**
     * 绑定实名。证件号只用来算 HMAC，明文不落库、不进日志；姓名只做格式检查，不落库。
     * 一个账号只能实名一次，一个证件只能绑一个账号。
     */
    public void bindRealName(long userId, String idNumber) {
        String normalized = ChineseIdNumber.normalize(idNumber)
                .orElseThrow(() -> BizException.badRequest("ID_NUMBER_INVALID", "证件号格式或校验位不正确"));
        String hash = realNameHasher.hash(normalized);
        int updated;
        try {
            // 条件里带 real_name_hash IS NULL：并发绑定时只有一次能成功，已实名的账号不会被覆盖
            updated = userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .set(User::getRealNameHash, hash)
                    .set(User::getRealNameVerifiedAt, LocalDateTime.now(clock))
                    .eq(User::getId, userId)
                    .isNull(User::getRealNameHash));
        } catch (DuplicateKeyException e) {
            throw BizException.conflict("ID_NUMBER_ALREADY_BOUND", "该证件已绑定其他账号");
        }
        if (updated == 0) {
            throw BizException.conflict("REAL_NAME_ALREADY_VERIFIED", "当前账号已完成实名，不能更换");
        }
    }

    private static String randomNickname() {
        StringBuilder sb = new StringBuilder("用户_");
        for (int i = 0; i < 6; i++) {
            sb.append(NICKNAME_CHARS.charAt(RANDOM.nextInt(NICKNAME_CHARS.length())));
        }
        return sb.toString();
    }
}
