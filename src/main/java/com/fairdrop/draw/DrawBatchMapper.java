package com.fairdrop.draw;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
interface DrawBatchMapper {
    int BATCH_SIZE = 1000;

    @Insert("""
            <script>
            INSERT INTO fd_draw_entry(drop_id,round_no,user_id,entry_ref,bucket_key,seats) VALUES
            <foreach collection="rows" item="r" separator=",">
                (#{dropId},#{round},#{r.userId},#{r.entryRef},#{r.bucketKey},#{r.seats})
            </foreach>
            </script>
            """)
    void insertEntries(
            @Param("dropId") long id,
            @Param("round") int round,
            @Param("rows") List<DrawAlgorithm.Entry> rows);

    @Insert("""
            <script>
            INSERT INTO fd_draw_result(drop_id,round_no,user_id,entry_ref,bucket_key,seats,score,bucket_rank,won) VALUES
            <foreach collection="rows" item="r" separator=",">
                (#{dropId},#{round},#{r.entry.userId},#{r.entry.entryRef},#{r.entry.bucketKey},#{r.entry.seats},
                 #{r.score},#{r.rank},#{r.won})
            </foreach>
            </script>
            """)
    void insertResults(
            @Param("dropId") long id,
            @Param("round") int round,
            @Param("rows") List<DrawAlgorithm.Result> rows);
}
