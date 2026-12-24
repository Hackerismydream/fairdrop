package com.fairdrop.drop;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface DropSkuMapper extends BaseMapper<DropSku> {

    default List<DropSku> selectByDropId(long dropId) {
        return selectList(new LambdaQueryWrapper<DropSku>()
                .eq(DropSku::getDropId, dropId)
                .orderByAsc(DropSku::getId));
    }

    /** 一次查出一批发售的全部款式，列表页不用每场发售查一次。 */
    default List<DropSku> selectByDropIds(Collection<Long> dropIds) {
        if (dropIds.isEmpty()) {
            // IN () 是非法的 SQL
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DropSku>()
                .in(DropSku::getDropId, dropIds)
                .orderByAsc(DropSku::getId));
    }

    default int deleteByDropId(long dropId) {
        return delete(new LambdaQueryWrapper<DropSku>().eq(DropSku::getDropId, dropId));
    }
}
