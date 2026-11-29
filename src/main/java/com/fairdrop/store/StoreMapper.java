package com.fairdrop.store;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 门店表的 SQL。按主键的增删改查用 BaseMapper 自带的 insert / selectById / updateById；
 * 下面是 BaseMapper 没有的几条。
 */
@Mapper
public interface StoreMapper extends BaseMapper<Store> {

    /** 用户端列表：只要启用的。 */
    default List<Store> selectEnabled() {
        return selectList(new LambdaQueryWrapper<Store>()
                .eq(Store::getEnabled, true)
                .orderByAsc(Store::getId));
    }

    /**
     * 管理端的一页门店，按名字模糊查；nameKeyword 为 null 时不加条件。按 id 排序：不指定顺序的话，
     * MySQL 不保证两次查询的行序一致，翻页时可能重复或漏掉。
     *
     * <p>limit、offset 是校验过的数字，拼进 SQL 没有注入风险；用户输入的名字走参数绑定。
     */
    default List<Store> selectPageByName(String nameKeyword, long offset, int limit) {
        return selectList(whereNameContains(nameKeyword)
                .orderByAsc(Store::getId)
                .last("LIMIT " + limit + " OFFSET " + offset));
    }

    default long countByName(String nameKeyword) {
        return selectCount(whereNameContains(nameKeyword));
    }

    /** 启用或停用。不存在的门店返回 0；状态本来就是这个值时 MySQL 驱动默认也返回 1（匹配行数，不是改动行数）。 */
    @Update("UPDATE fd_store SET enabled = #{enabled} WHERE id = #{id}")
    int updateEnabled(@Param("id") long id, @Param("enabled") boolean enabled);

    /**
     * name LIKE '%关键字%'。关键字里的 % 和 _ 在 LIKE 里是通配符，先转义成普通字符：
     * 不转义的话，搜「_」会匹配所有门店。
     */
    private static LambdaQueryWrapper<Store> whereNameContains(String nameKeyword) {
        String escaped = nameKeyword == null ? null
                : nameKeyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return new LambdaQueryWrapper<Store>().like(escaped != null, Store::getName, escaped);
    }
}
