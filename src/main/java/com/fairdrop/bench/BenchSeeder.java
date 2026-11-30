package com.fairdrop.bench;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.auth.BenchTokenIssuer;
import com.fairdrop.auth.LoginUser;
import com.fairdrop.auth.TokenStore;
import com.fairdrop.config.FairdropProperties;
import com.fairdrop.user.User;
import com.fairdrop.user.UserMapper;
import com.fairdrop.user.UserRole;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 只给压测用（bench profile）：应用就绪后准备 N 个压测用户和登录 token，写进文件给 bench/LoadGen.java 读。
 *
 * <ul>
 *   <li>用户：手机号 170 + 8 位序号（17000000001 起），已实名。实名哈希是「bench-user-序号」的 SHA-256，
 *       不是真实证件算出来的，只为了满足潮玩外壳的资格规则和唯一索引；</li>
 *   <li>直接多行 INSERT 写 fd_user，已经有的跳过，所以可以重复启动；</li>
 *   <li>token 每次启动都重新签（Redis 可能在两次压测之间被清过），格式和正常登录签出来的一样；</li>
 *   <li>另给 dev 种子数据里的管理员签一个 token。</li>
 * </ul>
 * 写文件先写临时文件再改名，压测脚本看到文件就说明写完了。
 */
@Component
@Profile("bench")
public class BenchSeeder implements ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(BenchSeeder.class);
    static final String PHONE_PREFIX = "170";
    private static final int INSERT_CHUNK = 2000;

    private final JdbcTemplate jdbc;
    private final UserMapper userMapper;
    private final BenchTokenIssuer bulkIssuer;
    private final TokenStore tokenStore;
    private final BenchProperties bench;
    private final String adminPhone;
    private final Clock clock;

    public BenchSeeder(JdbcTemplate jdbc, UserMapper userMapper, BenchTokenIssuer bulkIssuer, TokenStore tokenStore,
                       BenchProperties bench, FairdropProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.userMapper = userMapper;
        this.bulkIssuer = bulkIssuer;
        this.tokenStore = tokenStore;
        this.bench = bench;
        this.adminPhone = properties.dev() == null ? null : properties.dev().adminPhone();
        this.clock = clock;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        var env = event.getApplicationContext().getEnvironment();
        log.info("Bench config profiles={} ackMode={} cache.enabled={} ratelimit.registration-enabled={} restart-exemption={}",
                String.join(",", env.getActiveProfiles()), env.getRequiredProperty("fairdrop.registration.ack-mode"),
                env.getProperty("fairdrop.cache.enabled", "unset"),
                env.getProperty("fairdrop.ratelimit.registration-enabled", "unset"),
                env.getProperty("fairdrop.registration.verify.restart-exemption", "false"));
        int n = bench.seedUsers();
        if (n <= 0) {
            log.info("压测初始化：fairdrop.bench.seed-users 没设，不准备压测用户");
            return;
        }
        if (n > 99_999_999) {
            throw new IllegalArgumentException("fairdrop.bench.seed-users 最多 99999999");
        }
        long started = System.nanoTime();
        insertUsers(n);
        List<Long> ids = loadIds(n);
        List<LoginUser> users = new ArrayList<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            users.add(new LoginUser(ids.get(i), nickname(i + 1), UserRole.USER));
        }
        List<String> tokens = bulkIssuer.issueAll(users);
        writeTokens(ids, tokens);
        writeAdminToken();
        log.info("压测初始化完成：{} 个用户（id {}..{}），token 写到 {}，用时 {}ms（只用于压测）", ids.size(),
                ids.get(0), ids.get(ids.size() - 1), Path.of(bench.tokenFile()).toAbsolutePath(),
                (System.nanoTime() - started) / 1_000_000);
    }

    private void insertUsers(int n) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(clock));
        for (int from = 1; from <= n; from += INSERT_CHUNK) {
            int to = Math.min(n, from + INSERT_CHUNK - 1);
            StringBuilder sql = new StringBuilder(
                    "INSERT INTO fd_user (phone, nickname, role, real_name_hash, real_name_verified_at) VALUES ");
            List<Object> args = new ArrayList<>((to - from + 1) * 5);
            for (int i = from; i <= to; i++) {
                sql.append(i == from ? "" : ",").append("(?,?,?,?,?)");
                args.add(phone(i));
                args.add(nickname(i));
                args.add(UserRole.USER.name());
                args.add(realNameHash(i));
                args.add(now);
            }
            // 已经有的用户（上一次压测准备的）保持不变
            sql.append(" ON DUPLICATE KEY UPDATE nickname = nickname");
            jdbc.update(sql.toString(), args.toArray());
        }
    }

    /** 按序号顺序取 id。手机号是定长的，按字符串比较就是按序号比较。 */
    private List<Long> loadIds(int n) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM fd_user WHERE phone BETWEEN ? AND ? ORDER BY phone", Long.class, phone(1), phone(n));
        if (ids.size() != n) {
            throw new IllegalStateException("压测用户应该有 " + n + " 个，库里只查到 " + ids.size() + " 个");
        }
        return ids;
    }

    private void writeTokens(List<Long> ids, List<String> tokens) {
        writeAtomically(Path.of(bench.tokenFile()), w -> {
            w.write("userId,token\n");
            for (int i = 0; i < ids.size(); i++) {
                w.write(ids.get(i) + "," + tokens.get(i) + "\n");
            }
        });
    }

    private void writeAdminToken() {
        if (adminPhone == null || adminPhone.isBlank()) {
            throw new IllegalStateException("bench profile 要和 dev 一起用：没有 fairdrop.dev.admin-phone");
        }
        User admin = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, adminPhone));
        if (admin == null || admin.getRole() != UserRole.ADMIN) {
            throw new IllegalStateException("找不到 dev 种子数据里的管理员，手机号 " + adminPhone);
        }
        String token = tokenStore.issue(new LoginUser(admin.getId(), admin.getNickname(), UserRole.ADMIN));
        writeAtomically(Path.of(bench.adminTokenFile()), w -> w.write(token + "\n"));
    }

    private interface WriterBody {
        void write(Writer w) throws IOException;
    }

    private static void writeAtomically(Path target, WriterBody body) {
        try {
            Path dir = target.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, target.getFileName().toString(), ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                body.write(w);
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("写压测文件失败: " + target, e);
        }
    }

    static String phone(int seq) {
        return PHONE_PREFIX + String.format("%08d", seq);
    }

    private static String nickname(int seq) {
        return "bench_" + seq;
    }

    private static String realNameHash(int seq) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("bench-user-" + seq).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
