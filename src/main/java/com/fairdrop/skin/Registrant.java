package com.fairdrop.skin;

/**
 * 资格规则能看到的「登记人」信息。只放规则需要的事实，不把实名哈希这类数据传进去。
 * 后续外壳需要更多事实（比如学号、同行人）时在这里加字段。
 */
public record Registrant(long userId, boolean realNameVerified) {
}
