package com.fairdrop.cache.domain;

import java.time.LocalDateTime;

/** 正式发布后内容冻结。演练允许缩短截止时间，所以它也是版本的一部分。 */
public record PageVersion(String skin, String status, LocalDateTime closesAt) {}
