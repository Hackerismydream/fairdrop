package com.fairdrop.drop;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 发售里的一个款式和它的总名额。 */
@TableName("fd_drop_sku")
public class DropSku {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long dropId;
    private String name;
    private Integer totalQuota;
    private int priceCents;

    public int getPriceCents() { return priceCents; }
    public void setPriceCents(int priceCents) { this.priceCents = priceCents; }
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static DropSku of(long dropId, String name, int totalQuota) {
        return of(dropId, name, totalQuota, 0);
    }

    public static DropSku of(long dropId, String name, int totalQuota, int priceCents) {
        DropSku sku = new DropSku();
        sku.setDropId(dropId);
        sku.setName(name);
        sku.setTotalQuota(totalQuota);
        sku.setPriceCents(priceCents);
        return sku;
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

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Integer getTotalQuota() {
        return totalQuota;
    }

    public void setTotalQuota(Integer totalQuota) {
        this.totalQuota = totalQuota;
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
