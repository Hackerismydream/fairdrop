package com.fairdrop.drop;

import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class DropStateService {
    private final DropMapper drops;

    public DropStateService(DropMapper drops) {
        this.drops = drops;
    }

    /** 锁定任意外壳的发售直到调用方提交。发售不存在时返回 null。 */
    public Drop lockForUpdate(long dropId) {
        return drops.lockById(dropId);
    }

    /** 只有已发布的发售能标为已抽签，返回值表示状态是否成功迁移。 */
    public boolean markDrawn(long dropId) {
        return drops.markDrawn(dropId) == 1;
    }

    /** 只有仍处于已发布状态且新时间更早时才会更新。 */
    public boolean shortenCloseForBench(long dropId, LocalDateTime closesAt) {
        return drops.benchShortenClose(dropId, closesAt) == 1;
    }
}
