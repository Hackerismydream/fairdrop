package com.fairdrop.store;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** 提货门店。x / y 是经度 / 纬度，范围和 Redis GEO 一致，可以写进 GEO 做「附近门店」。 */
@TableName("fd_store")
public class Store {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private Double x;
    private Double y;
    private String address;
    private LocalTime openTime;
    private LocalTime closeTime;
    /** 停用的门店不出现在用户端列表。插入时不设就用表上的默认值 TRUE。 */
    private Boolean enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static Store of(String name, double x, double y, String address, LocalTime openTime, LocalTime closeTime) {
        Store s = new Store();
        s.setName(name);
        s.setX(x);
        s.setY(y);
        s.setAddress(address);
        s.setOpenTime(openTime);
        s.setCloseTime(closeTime);
        return s;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Double getX() {
        return x;
    }

    public void setX(Double x) {
        this.x = x;
    }

    public Double getY() {
        return y;
    }

    public void setY(Double y) {
        this.y = y;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public LocalTime getOpenTime() {
        return openTime;
    }

    public void setOpenTime(LocalTime openTime) {
        this.openTime = openTime;
    }

    public LocalTime getCloseTime() {
        return closeTime;
    }

    public void setCloseTime(LocalTime closeTime) {
        this.closeTime = closeTime;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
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
