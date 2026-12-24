package com.fairdrop.registration;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/**
 * 一条登记，对应 fd_registration。(drop_id, user_id) 唯一。
 *
 * <p>acceptedAt 是受理时间：BROKER_CONFIRM、REDIS_STREAM 下是 Redis 受理时的时间（Lua 里 redis.call('TIME') 的结果），
 * SYNC_DB 下是应用的 Clock 判登记阶段时的那个时刻。createdAt 是落库时间（数据库默认值）。
 * 前两种模式下两者之间隔着消息队列；判断「是不是截止前登记的」只看 acceptedAt。
 */
@TableName("fd_registration")
public class Registration {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long dropId;
    private Long userId;
    private Long skuId;
    private LocalDateTime acceptedAt;
    private LocalDateTime createdAt;

    public static Registration of(long dropId, long userId, long skuId, LocalDateTime acceptedAt) {
        Registration r = new Registration();
        r.setDropId(dropId);
        r.setUserId(userId);
        r.setSkuId(skuId);
        r.setAcceptedAt(acceptedAt);
        return r;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getDropId() {
        return dropId;
    }

    public void setDropId(Long dropId) {
        this.dropId = dropId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public Long getSkuId() {
        return skuId;
    }

    public void setSkuId(Long skuId) {
        this.skuId = skuId;
    }

    public LocalDateTime getAcceptedAt() {
        return acceptedAt;
    }

    public void setAcceptedAt(LocalDateTime acceptedAt) {
        this.acceptedAt = acceptedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
