package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.IllegalTransactionStateException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@DirtiesContext
class DrawAnchorIntegrationTest extends DrawApiTestBase {
    @Autowired CommitLog log;

    @Test
    void canonicalMapAndRecordOrderAndEscaping() {
        record Words(String z, String a) {}
        String text = "引号\"、斜杠\\和\n换行";
        String raw = DrawJson.canonical(Map.of("z", text, "a", "甲"));
        assertThat(raw)
                .isEqualTo("{\"a\":\"甲\",\"z\":\"引号\\\"、斜杠\\\\和\\n换行\"}")
                .isEqualTo(DrawJson.canonical(new Words(text, "甲")));
    }

    @Test
    void anchorsShareSkinChainAndRollBackOnInvalidOrDuplicateAppend() throws Exception {
        long id = create(false).id();
        Instant at = clock.instant().plusNanos(432100);
        var anchor =
                json.createObjectNode()
                        .put("type", "announcement")
                        .put("anchorVersion", 1)
                        .put("dropId", id)
                        .put("publishedAt", DrawJson.time(at))
                        .put("configHash", publication.document(id).configHash())
                        .put("verdict", "CONSISTENT")
                        .putNull("overrideSha256")
                        .put("checkId", 4)
                        .put("announcementId", 3)
                        .put("version", 1)
                        .put("bodySha256", DrawAlgorithm.hash("公告\n正文"));
        String raw = DrawJson.canonical(json.convertValue(anchor, Map.class));
        assertThatThrownBy(() -> log.appendAnchor(SKIN, id, raw, at))
                .isInstanceOf(IllegalTransactionStateException.class);
        var before = log.after(SKIN, 0);
        for (String foreignSkin : List.of("other", "Trendy-Toy")) {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> log.appendAnchor(foreignSkin, id, raw, at)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("外壳");
        }
        assertThat(log.after(SKIN, 0)).isEqualTo(before);
        assertThat(log.after("other", 0)).isEmpty();
        for (var bad :
                List.of(
                        anchor.deepCopy().put("dropId", id + 1),
                        anchor.deepCopy().put("publishedAt", DrawJson.time(at.plusMillis(1))),
                        anchor.deepCopy().put("anchorVersion", 2),
                        anchor.deepCopy().put("type", "other"),
                        anchor.deepCopy().put("overrideSha256", "bad"),
                        anchor.deepCopy().put("overrideSha256", "0".repeat(64)),
                        anchor.deepCopy().put("verdict", "UNDETERMINED"),
                        anchor.deepCopy().put("configHash", "0".repeat(64)))) {
            assertThatThrownBy(
                            () ->
                                    tx.executeWithoutResult(
                                            s -> log.appendAnchor(SKIN, id, bad.toString(), at)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(log.after(SKIN, 0)).isEqualTo(before);
        tx.executeWithoutResult(s -> log.appendAnchor(SKIN, id, raw, at));
        var anchorLine = log.after(SKIN, 0, id).get(0);
        assertThat(anchorLine.drawJsonSha256()).isEqualTo(DrawAlgorithm.hash(raw));
        assertThat(anchorLine.createdAt()).isEqualTo(DrawJson.time(at));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> log.appendAnchor(SKIN, id, raw, at)))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(
                        db.sql("SELECT last_seq,last_hash FROM fd_draw_log_head WHERE skin=?")
                                .param(SKIN)
                                .query(CommitLog.Head.class)
                                .single())
                .isEqualTo(new CommitLog.Head(anchorLine.seq(), anchorLine.entryHash()));
        String filter = "/api/draws/log?dropId=" + id;
        assertThat(download(filter))
                .isEqualTo(download("/api/draws/log?after=" + (anchorLine.seq() - 1)));
        assertThat(download("/api/draws/log?dropId=99999999")).isEmpty();
        mvc.perform(get("/api/draws/log?dropId=0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        roster.freeze(id, false);
        var both = log.after(SKIN, 0, id);
        assertThat(both).extracting(CommitLog.Line::roundNo).containsExactly(0, 1);
        assertThat(download(filter + "&after=" + anchorLine.seq()).lines().count()).isEqualTo(1);
        var doc = (ObjectNode) json.readTree(download("/api/drops/" + id + "/draw"));
        doc.putObject("announcement").put("anchor", raw).put("title", "公告").put("body", "正文");
        assertThat(exportAndVerify(id, doc, List.of())).contains("只核对了公告");
    }
}
