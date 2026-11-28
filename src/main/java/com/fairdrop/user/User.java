package com.fairdrop.user;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 用户。实名信息只存 HMAC 哈希（realNameHash），姓名和证件号明文都不落库。 */
@TableName("fd_user")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String phone;
    private String nickname;
    private UserRole role;
    private String realNameHash;
    private LocalDateTime realNameVerifiedAt;
    /** 由数据库默认值填充，插入时为 null 即不写这一列。 */
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public boolean realNameVerified() {
        return realNameHash != null;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public UserRole getRole() {
        return role;
    }

    public void setRole(UserRole role) {
        this.role = role;
    }

    public String getRealNameHash() {
        return realNameHash;
    }

    public void setRealNameHash(String realNameHash) {
        this.realNameHash = realNameHash;
    }

    public LocalDateTime getRealNameVerifiedAt() {
        return realNameVerifiedAt;
    }

    public void setRealNameVerifiedAt(LocalDateTime realNameVerifiedAt) {
        this.realNameVerifiedAt = realNameVerifiedAt;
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
