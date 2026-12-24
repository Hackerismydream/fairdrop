package com.fairdrop.user;

/** 用户角色。数据库里按枚举名存（USER / ADMIN），表上有 CHECK 约束。 */
public enum UserRole {
    USER,
    ADMIN
}
