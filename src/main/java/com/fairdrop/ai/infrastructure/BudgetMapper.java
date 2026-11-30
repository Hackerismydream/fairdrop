package com.fairdrop.ai.infrastructure;

import com.fairdrop.ai.domain.BudgetRepository.Balance;
import com.fairdrop.ai.domain.LlmFeature;

import org.apache.ibatis.annotations.*;

import java.time.LocalDate;

@Mapper
public interface BudgetMapper {
    // 先拿排他行锁。并发 INSERT IGNORE 在重复键上拿共享锁，随后一起升级 UPDATE 容易死锁。
    @Insert(
            """
            INSERT INTO fd_ai_budget(feature,day,updated_at) VALUES(#{feature},#{day},NOW(3))
            ON DUPLICATE KEY UPDATE updated_at=updated_at
            """)
    void ensure(LlmFeature feature, LocalDate day);

    @Update(
            """
            UPDATE fd_ai_budget SET calls_used=calls_used+1,cost_micro_yuan=cost_micro_yuan+#{reserve},updated_at=NOW(3)
            WHERE feature=#{feature} AND day=#{day} AND calls_used < #{callCap} AND cost_micro_yuan <= #{costCap}-#{reserve}
            """)
    int reserve(LlmFeature feature, LocalDate day, long reserve, int callCap, long costCap);

    @Update(
            """
            UPDATE fd_ai_budget SET cost_micro_yuan=cost_micro_yuan-#{reserved}+#{actual},updated_at=NOW(3)
            WHERE feature=#{feature} AND day=#{day}
            """)
    int settle(LlmFeature feature, LocalDate day, long reserved, long actual);

    @Select(
            "SELECT calls_used,cost_micro_yuan FROM fd_ai_budget WHERE feature=#{feature} AND"
                + " day=#{day}")
    Balance balance(LlmFeature feature, LocalDate day);
}
