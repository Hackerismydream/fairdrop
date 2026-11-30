package com.fairdrop.draw;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
interface MyDrawMapper {
    record Row(
            long dropId,
            String status,
            String configSnapshot,
            String entryRef,
            String bucketKey,
            Integer bucketRank,
            Boolean won,
            String excludedRef,
            String reasonCode) {}

    @Select(
            """
<script>
SELECT x.drop_id,x.status,d.config_snapshot,e.entry_ref,e.bucket_key,
       r.bucket_rank,r.won,ex.entry_ref AS excluded_ref,ex.reason_code
FROM fd_draw x JOIN fd_drop d ON d.id=x.drop_id
LEFT JOIN fd_draw_entry e ON e.drop_id=x.drop_id AND e.round_no=x.round_no AND e.user_id=#{userId}
LEFT JOIN fd_draw_result r ON r.drop_id=x.drop_id AND r.round_no=x.round_no AND r.user_id=#{userId}
     AND x.status='PUBLISHED'
LEFT JOIN fd_draw_exclusion ex ON ex.drop_id=x.drop_id AND ex.user_id=#{userId} AND ex.entry_ref IS NOT NULL
WHERE x.round_no=1 AND x.drop_id IN
<foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
</script>
""")
    List<Row> rows(@Param("userId") long userId, @Param("ids") Collection<Long> ids);
}
