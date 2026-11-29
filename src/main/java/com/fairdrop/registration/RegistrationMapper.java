package com.fairdrop.registration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RegistrationMapper extends BaseMapper<Registration> {

    /**
     * 一条多行 INSERT 写入一批登记，(drop_id, user_id) 撞唯一索引的行按「已存在」处理，不报错。
     *
     * <p>不用 MyBatis-Plus 的 saveBatch：它是逐条 INSERT，一条重复整批失败。
     * 也不用 INSERT IGNORE：它会把「列不能为空」「数据截断」这类真错误也降成警告，悄悄写进默认值。
     * ON DUPLICATE KEY UPDATE 只吞重复键，别的错误照常抛出。
     *
     * <p>UPDATE 子句故意写成 user_id = user_id，不写常见的 id = id：同一批里有两条同一个人的登记时（重发就会这样），
     * 第二条撞上的是这条语句刚插入、刚分配了自增 id 的那一行，再给自增列赋值，MySQL 会报
     * 「Auto-increment value in UPDATE conflicts with internally generated values」，整批失败。
     *
     * <p>一条语句在 InnoDB 里是原子的，连接是自动提交，所以方法返回时这批已经提交，调用方此时再 ack。
     *
     * @return MySQL 的 affected rows（新插入的行算 1，重复的行在 Connector/J 默认配置下也算 1），只用于日志
     */
    @Insert({"<script>",
            "INSERT INTO fd_registration (drop_id, user_id, sku_id, accepted_at) VALUES",
            "<foreach collection='rows' item='r' separator=','>",
            "(#{r.dropId}, #{r.userId}, #{r.skuId}, #{r.acceptedAt})",
            "</foreach>",
            "ON DUPLICATE KEY UPDATE user_id = user_id",
            "</script>"})
    int insertIgnoringDuplicates(@Param("rows") List<Registration> rows);

    default Registration findOne(long dropId, long userId) {
        return selectOne(new LambdaQueryWrapper<Registration>()
                .eq(Registration::getDropId, dropId)
                .eq(Registration::getUserId, userId));
    }

    default long countByDrop(long dropId) {
        return selectCount(new LambdaQueryWrapper<Registration>().eq(Registration::getDropId, dropId));
    }

    /** 这场发售在库里有没有登记。走唯一索引 (drop_id, user_id) 的最左前缀，找到一行就停。 */
    @Select("SELECT EXISTS (SELECT 1 FROM fd_registration WHERE drop_id = #{dropId})")
    boolean existsByDrop(@Param("dropId") long dropId);

    /**
     * 「我的登记」列表的一页：这个人在这些发售里的登记，落库时间新的在前。走 idx_registration_user (user_id, created_at)，
     * 倒着扫这个人的索引，drop_id 在索引之外过滤，数到 limit 行就停，不排序（EXPLAIN 见 docs/database.md）。
     * id 跟在 created_at 后面打破同一毫秒落库的平局，翻页才稳定；二级索引里本来就带着主键，这样排序仍然走索引。
     *
     * @param dropIds 不能为空（IN () 是非法的 SQL），调用方先判断
     * @param limit   调用方传每页条数 + 1，多取的一条用来判断还有没有下一页
     */
    @Select({"<script>",
            "SELECT drop_id, sku_id, accepted_at, created_at FROM fd_registration",
            "WHERE user_id = #{userId} AND drop_id IN",
            "<foreach collection='dropIds' item='d' open='(' separator=',' close=')'>#{d}</foreach>",
            "ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}",
            "</script>"})
    List<Registration> selectPageOfUser(@Param("userId") long userId, @Param("dropIds") Collection<Long> dropIds,
                                        @Param("limit") int limit, @Param("offset") long offset);

    /** 退出核对模式时按库重建 Redis 用：只取用户、款式、受理时间三列。 */
    default List<Registration> findAllByDrop(long dropId) {
        return selectList(new LambdaQueryWrapper<Registration>()
                .select(Registration::getUserId, Registration::getSkuId, Registration::getAcceptedAt)
                .eq(Registration::getDropId, dropId));
    }
}
