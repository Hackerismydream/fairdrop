package com.fairdrop.payment.infrastructure;

import com.fairdrop.payment.domain.BackfillRepository.LostRank;

import org.apache.ibatis.annotations.*;

import java.util.*;

@Mapper
interface LostRanksMapper {
    @Select(
            """
<script>
SELECT k.drop_id,k.bucket_key,k.bucket_rank FROM (
    <foreach collection="keys" item="k" separator=" UNION ALL ">
    SELECT #{k.dropId} AS drop_id, #{k.bucketKey} AS bucket_key, #{k.bucketRank} AS bucket_rank
    </foreach>
) k JOIN fd_backfill_cursor c ON c.drop_id=k.drop_id AND c.bucket_key=k.bucket_key
JOIN fd_order_issue i ON i.drop_id=c.drop_id WHERE k.bucket_rank &gt;= c.next_rank
AND (c.exhausted_at IS NOT NULL OR NOW(3)&gt;=TIMESTAMPADD(MICROSECOND,#{graceMicros},i.backfill_deadline))
</script>
""")
    List<LostRank> lost(
            @Param("keys") Collection<LostRank> keys, @Param("graceMicros") long graceMicros);
}
