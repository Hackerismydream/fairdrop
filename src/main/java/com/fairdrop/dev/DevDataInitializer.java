package com.fairdrop.dev;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.config.FairdropProperties;
import com.fairdrop.draw.DrawConfiguration;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.skin.SkinRegistry;
import com.fairdrop.skin.sneaker.SneakerSkin;
import com.fairdrop.skin.trendytoy.TrendyToySkin;
import com.fairdrop.store.Store;
import com.fairdrop.store.StoreMapper;
import com.fairdrop.user.User;
import com.fairdrop.user.UserMapper;
import com.fairdrop.user.UserRole;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * dev 环境的种子数据，每次启动检查一遍，缺什么补什么（幂等）：
 * <ul>
 *   <li>几家门店（库里一家都没有时插入）；</li>
 *   <li>演示管理员，以及用于双人放行的第二位管理员（手机号由 fairdrop.dev 配置）；</li>
 *   <li>当前外壳没有开放登记的已发布发售时，补一场潮玩或球鞋示例发售，其他外壳跳过。</li>
 * </ul>
 * 发售时间相对启动时间生成，而不是写死在 SQL 里，所以什么时候 clone 下来跑都有一场「登记中」的发售。
 * 门店和发售都是虚构的示例数据。
 */
@Component
@Profile("dev")
public class DevDataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DevDataInitializer.class);

    private final StoreMapper storeMapper;
    private final UserMapper userMapper;
    private final DropMapper dropMapper;
    private final DrawConfiguration drawConfiguration;
    private final DropSkuMapper skuMapper;
    private final SkinRegistry skins;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String adminPhone;
    private final String secondAdminPhone;

    public DevDataInitializer(StoreMapper storeMapper, UserMapper userMapper, DropMapper dropMapper,
                              DropSkuMapper skuMapper, SkinRegistry skins, TransactionTemplate tx, Clock clock,
                              FairdropProperties properties, DrawConfiguration drawConfiguration) {
        this.storeMapper = storeMapper;
        this.userMapper = userMapper;
        this.dropMapper = dropMapper;
        this.drawConfiguration = drawConfiguration;
        this.skuMapper = skuMapper;
        this.skins = skins;
        this.tx = tx;
        this.clock = clock;
        this.secondAdminPhone = properties.dev() == null ? null : properties.dev().secondAdminPhone();
        this.adminPhone = properties.dev() == null ? null : properties.dev().adminPhone();
    }

    @Override
    public void run(ApplicationArguments args) {
        long stores = seedStores();
        seedAdmin(adminPhone);
        seedAdmin(secondAdminPhone);
        String skin = skins.activeSkin();
        DropSeed seed = switch (skin) {
            case TrendyToySkin.ID -> new DropSeed("潮玩", "【示例】云朵熊「晴空」系列 首发登记",
                    List.of(new SkuSeed("晴空·常规款", 300, 0), new SkuSeed("晴空·限定金色款", 30, 0)));
            case SneakerSkin.ID -> new DropSeed("球鞋", "【示例】限量球鞋 首发登记",
                    List.of(new SkuSeed("42 码", 2, 69900), new SkuSeed("43 码", 3, 69900)));
            default -> null;
        };
        if (seed == null) {
            log.info("当前外壳是 {}，不生成示例发售", skin);
            return;
        }
        Long dropId = seedOpenDrop(skin, seed);
        log.info("dev 种子数据就绪：门店 {} 家，管理员手机号 {}，登记中的{}发售 id={}",
                stores, mask(adminPhone), seed.label(), dropId);
    }

    private record DropSeed(String label, String title, List<SkuSeed> skus) {}

    private record SkuSeed(String name, int quota, int priceCents) {}

    private long seedStores() {
        if (storeMapper.selectCount(null) == 0) {
            List.of(
                    Store.of("FairDrop 静安店（示例）", 121.4480, 31.2290, "上海市静安区（示例地址）",
                            LocalTime.of(10, 0), LocalTime.of(22, 0)),
                    Store.of("FairDrop 徐汇店（示例）", 121.4370, 31.1880, "上海市徐汇区（示例地址）",
                            LocalTime.of(10, 0), LocalTime.of(22, 0)),
                    Store.of("FairDrop 浦东店（示例）", 121.5060, 31.2400, "上海市浦东新区（示例地址）",
                            LocalTime.of(10, 0), LocalTime.of(21, 30)),
                    Store.of("FairDrop 杨浦大学城店（示例）", 121.5030, 31.3010, "上海市杨浦区（示例地址）",
                            LocalTime.of(11, 0), LocalTime.of(21, 0))
            ).forEach(storeMapper::insert);
        }
        return storeMapper.selectCount(null);
    }

    private void seedAdmin(String adminPhone) {
        if (adminPhone == null || adminPhone.isBlank()) {
            return;
        }
        User admin = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, adminPhone));
        if (admin == null) {
            User user = new User();
            user.setPhone(adminPhone);
            user.setNickname("管理员");
            user.setRole(UserRole.ADMIN);
            userMapper.insert(user);
        } else if (admin.getRole() != UserRole.ADMIN) {
            admin.setRole(UserRole.ADMIN);
            userMapper.updateById(admin);
        }
    }

    private Long seedOpenDrop(String skin, DropSeed seed) {
        LocalDateTime now = LocalDateTime.now(clock);
        Drop open = dropMapper.selectOne(new LambdaQueryWrapper<Drop>()
                .eq(Drop::getSkin, skin)
                .eq(Drop::getStatus, DropStatus.PUBLISHED)
                .le(Drop::getOpensAt, now)
                .gt(Drop::getClosesAt, now)
                .orderByDesc(Drop::getId)
                .last("LIMIT 1"));
        if (open != null) {
            return open.getId();
        }
        LocalDateTime opensAt = now.truncatedTo(ChronoUnit.HOURS).minusHours(1);
        Drop drop = new Drop();
        drop.setTitle(seed.title());
        drop.setSkin(skin);
        drop.setOpensAt(opensAt);
        drop.setClosesAt(opensAt.plusDays(7));
        drop.setDrawAt(opensAt.plusDays(7).plusHours(1));
        drop.setPaymentWindowMinutes(30);
        drop.setStatus(DropStatus.PUBLISHED);
        return tx.execute(status -> {
            dropMapper.insert(drop);
            for (SkuSeed sku : seed.skus()) {
                skuMapper.insert(DropSku.of(drop.getId(), sku.name(), sku.quota(), sku.priceCents()));
            }
            drawConfiguration.pinPublished(drop.getId());
            return drop.getId();
        });
    }

    private static String mask(String phone) {
        return phone == null || phone.length() != 11 ? String.valueOf(phone)
                : phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
