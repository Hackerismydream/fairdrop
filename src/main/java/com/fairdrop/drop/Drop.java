package com.fairdrop.drop;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 一场发售。表名是 fd_drop（drop 是 MySQL 保留字）。 */
@TableName("fd_drop")
public class Drop {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String title;
    /** 外壳 id，比如 trendy-toy。 */
    private String skin;
    private LocalDateTime opensAt;
    /** 截止时间，不含：now 等于 closesAt 时已截止。 */
    private LocalDateTime closesAt;
    private LocalDateTime drawAt;
    private Integer paymentWindowMinutes;
    private DropStatus status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** 按传入的服务端时间算当前处于哪个登记阶段。 */
    public DropPhase phaseAt(LocalDateTime now) {
        return switch (status) {
            case DRAFT, CANCELLED -> DropPhase.UNAVAILABLE;
            case DRAWN -> DropPhase.CLOSED;
            case PUBLISHED -> {
                if (now.isBefore(opensAt)) {
                    yield DropPhase.UPCOMING;
                }
                yield now.isBefore(closesAt) ? DropPhase.OPEN : DropPhase.CLOSED;
            }
        };
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getSkin() {
        return skin;
    }

    public void setSkin(String skin) {
        this.skin = skin;
    }

    public LocalDateTime getOpensAt() {
        return opensAt;
    }

    public void setOpensAt(LocalDateTime opensAt) {
        this.opensAt = opensAt;
    }

    public LocalDateTime getClosesAt() {
        return closesAt;
    }

    public void setClosesAt(LocalDateTime closesAt) {
        this.closesAt = closesAt;
    }

    public LocalDateTime getDrawAt() {
        return drawAt;
    }

    public void setDrawAt(LocalDateTime drawAt) {
        this.drawAt = drawAt;
    }

    public Integer getPaymentWindowMinutes() {
        return paymentWindowMinutes;
    }

    public void setPaymentWindowMinutes(Integer paymentWindowMinutes) {
        this.paymentWindowMinutes = paymentWindowMinutes;
    }

    public DropStatus getStatus() {
        return status;
    }

    public void setStatus(DropStatus status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
