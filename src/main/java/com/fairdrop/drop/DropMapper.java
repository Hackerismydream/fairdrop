package com.fairdrop.drop;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 发售表的 SQL。
 *
 * <p>改状态、改草稿的三条 UPDATE 都把「当前状态」写进 WHERE（条件更新），返回影响的行数：
 * 1 表示这一次改成了，0 表示行不存在或者状态已经不对了。判断和修改在同一条语句里，
 * 两个请求同时来，InnoDB 的行锁让它们排队，后一个看到的是前一个改完的状态，只会有一个返回 1。
 * 先 SELECT 出状态、在 Java 里判断、再 UPDATE 就做不到：两个请求可能都在对方 UPDATE 之前读到 DRAFT。
 */
@Mapper
public interface DropMapper extends BaseMapper<Drop> {

    @Select("SELECT * FROM fd_drop WHERE id=#{id} FOR UPDATE")
    Drop lockById(long id);

    @Select("SELECT * FROM fd_drop WHERE id=#{id} FOR SHARE")
    Drop shareById(long id);

    /** 改草稿的基本信息。不是草稿（已经发布或取消）就改不到。 */
    @Update("""
            UPDATE fd_drop
            SET title = #{title}, opens_at = #{opensAt}, closes_at = #{closesAt}, draw_at = #{drawAt},
                payment_window_minutes = #{paymentWindowMinutes}
            WHERE id = #{id} AND status = 'DRAFT'
            """)
    int updateDraft(Drop drop);

    @Update("""
            UPDATE fd_drop SET closes_at=#{closesAt}
            WHERE id=#{id} AND status='PUBLISHED' AND closes_at>#{closesAt}
            """)
    int benchShortenClose(long id, LocalDateTime closesAt);

    @Update("UPDATE fd_drop SET status='DRAWN' WHERE id=#{id} AND status='PUBLISHED'")
    int markDrawn(long id);

    @Select("SELECT id FROM fd_drop WHERE skin=#{skin} AND status='PUBLISHED' AND closes_at<=#{asOf}")
    List<Long> publishedClosedIds(String skin, LocalDateTime asOf);

    /** 草稿 → 已发布。 */
    @Update("UPDATE fd_drop SET status = 'PUBLISHED' WHERE id = #{id} AND status = 'DRAFT'")
    int publishDraft(@Param("id") long id);

    /** 草稿或已发布 → 已取消。已抽签、已取消的不能再取消。 */
    @Update("UPDATE fd_drop SET status = 'CANCELLED' WHERE id = #{id} AND status IN ('DRAFT', 'PUBLISHED')")
    int cancel(@Param("id") long id);

    /**
     * 「我的登记」列表要用的发售：这个外壳下、已发布、已抽签和已取消的（草稿用户看不到，不会有登记）。
     * 只取列表要显示的几列。一个外壳的发售是几十场的量级，不分页。
     */
    @Select("""
            SELECT id, title, status, opens_at, closes_at, draw_at
            FROM fd_drop
            WHERE skin = #{skin} AND status IN ('PUBLISHED', 'DRAWN', 'CANCELLED')
            """)
    List<Drop> selectListedForUser(@Param("skin") String skin);

    /** 管理端的一页发售，status 为 null 时不按状态过滤。新建的在前。 */
    default List<Drop> selectPage(DropStatus status, long offset, int limit) {
        return selectList(whereStatus(status)
                .orderByDesc(Drop::getId)
                .last("LIMIT " + limit + " OFFSET " + offset));
    }

    default long countByStatus(DropStatus status) {
        return selectCount(whereStatus(status));
    }

    private static LambdaQueryWrapper<Drop> whereStatus(DropStatus status) {
        return new LambdaQueryWrapper<Drop>().eq(status != null, Drop::getStatus, status);
    }
}
