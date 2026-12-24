package com.fairdrop.common;

import java.util.List;

/**
 * 分页查询的返回值。page 从 1 开始；total 是满足条件的总行数，前端用它算一共几页。
 *
 * <p>没有用 MyBatis-Plus 的分页插件：插件要另加依赖，而且没配好时 selectPage 不报错，只是悄悄返回全部行、total 为 0。
 * 一页数据就是两条 SQL：一条 COUNT，一条 LIMIT / OFFSET，写在各自的 Mapper 里，读代码时看得见。
 */
public record PageResult<T>(List<T> items, long total, int page, int size) {

    /** 第 page 页从第几行开始。用 long：page 很大时 int 乘出来会溢出成负数。 */
    public static long offsetOf(int page, int size) {
        return (long) (page - 1) * size;
    }
}
