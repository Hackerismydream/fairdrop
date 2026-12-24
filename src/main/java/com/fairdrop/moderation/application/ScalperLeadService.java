package com.fairdrop.moderation.application;

import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;
import com.fairdrop.drop.*;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.skin.SkinRegistry;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.time.*;
import java.util.*;

@Service
public class ScalperLeadService {
    private final DropStateService drops;
    private final SkinRegistry skins;
    private final DrawExclusionQuery draw;
    private final DrawRoster roster;
    private final LeadRepository leads;
    private final LeadAssessment assessment;
    private final Clock clock;

    public ScalperLeadService(
            DropStateService drops,
            SkinRegistry skins,
            DrawExclusionQuery draw,
            DrawRoster roster,
            LeadRepository leads,
            LeadAssessment assessment,
            Clock clock) {
        this.drops = drops;
        this.skins = skins;
        this.draw = draw;
        this.roster = roster;
        this.leads = leads;
        this.assessment = assessment;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void decide(
            long id,
            long leadId,
            LeadStatus expected,
            boolean exclude,
            long evidence,
            String note,
            long admin) {
        var drop = drops.lockForUpdate(id);
        if (drop == null || !skins.activeSkin().equals(drop.getSkin()))
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        if (draw.isFrozen(id)) throw BizException.conflict("DRAW_FROZEN", "名单已冻结");
        if (drop.getStatus() != DropStatus.PUBLISHED)
            throw BizException.conflict("DRAW_NOT_OPEN", "发售状态不可复核");
        var live = assessment.assess(id, drop.getClosesAt());
        var lead =
                live.leads().values().stream()
                        .filter(l -> l.id() == leadId)
                        .findFirst()
                        .orElseThrow(() -> BizException.notFound("LEAD_NOT_FOUND", "线索不存在"));
        if (lead.status() != expected) throw changed();
        if (expected == LeadStatus.LATE || expected == LeadStatus.WITHDRAWN)
            throw BizException.conflict("LEAD_NOT_DECIDABLE", "当前状态不可复核");
        long user = lead.userId();
        long latest = live.latest().getOrDefault(user, 0L);
        if (latest == 0 && exclude) throw BizException.conflict("LEAD_NO_EVIDENCE", "当前没有证据");
        if (evidence > latest || evidence < 0)
            throw BizException.badRequest("INVALID_REQUEST", "证据编号无效");
        String reason = draw.exclusionReasons(id, List.of(user)).get(user);
        if (exclude && reason == null) {
            roster.exclude(
                    id,
                    new DrawRoster.Exclusion(
                            user, DrawRoster.Reason.SCALPER_LEAD, "黄牛线索 #" + leadId, admin));
            reason = "SCALPER_LEAD";
        } else if (!exclude
                && lead.status() == LeadStatus.EXCLUDED
                && "SCALPER_LEAD".equals(reason)) {
            roster.remove(id, user);
        }
        if (!leads.decide(
                lead,
                expected,
                exclude ? LeadStatus.EXCLUDED : LeadStatus.DISMISSED,
                evidence,
                admin,
                note,
                exclude ? reason : null,
                LocalDateTime.now(clock))) throw changed();
    }

    private static BizException changed() {
        return BizException.conflict("LEAD_STATUS_CHANGED", "线索状态已变");
    }
}
