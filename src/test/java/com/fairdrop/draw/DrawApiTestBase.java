package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.drop.*;
import com.fairdrop.support.AdminApiTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.List;

abstract class DrawApiTestBase extends AdminApiTestBase {
    @Autowired AdminDropService drops;
    @Autowired DrawPublication publication;
    @Autowired DrawRoster roster;
    @Autowired DrawRunner runner;
    @Autowired JdbcClient db;
    @Autowired ObjectMapper json;
    @Autowired TransactionTemplate tx;
    @MockitoSpyBean Clock clock;
    @TempDir Path directory;
    static final String SKIN = "trendy-toy";

    void at(Instant instant) {
        doReturn(instant).when(clock).instant();
    }

    DropView create(boolean late) {
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var close = LocalDateTime.ofInstant(now.minusSeconds(300), DropConfigSnapshot.OFFSET);
        at(now.minusSeconds(400));
        var form =
                new DropForm(
                        "公示测试",
                        close.minusHours(1),
                        close,
                        late ? close : close.plusHours(1),
                        30,
                        List.of(new DropForm.SkuForm("甲", 1)));
        var drop = drops.publish(drops.createDraft(form).id());
        at(now);
        return drop;
    }

    Instant produced(long id) {
        var doc = publication.document(id);
        return DropConfigSnapshot.parse(doc.configSnapshot())
                .beacon()
                .chain()
                .time(doc.commitment().beaconRound());
    }

    void advance(long id) {
        runner.advance(
                db.sql("SELECT id,drop_id,round_no,status FROM fd_draw WHERE drop_id=?")
                        .param(id)
                        .query(DrawRunner.Work.class)
                        .single());
    }

    String download(String url) throws Exception {
        return mvc.perform(get(url))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    String exportAndVerify(long id, JsonNode document, List<String> names) throws Exception {
        String url = "/api/drops/" + id + "/draw";
        Files.writeString(directory.resolve("draw.json"), document.toString());
        for (String name : names)
            Files.writeString(directory.resolve(name), download(url + "/" + name));
        Files.writeString(directory.resolve("log.ndjson"), download("/api/draws/log"));
        var proc =
                new ProcessBuilder(
                                "python3",
                                "-I",
                                "tools/draw-verify/verify_draw.py",
                                directory.toString(),
                                "--log")
                        .redirectErrorStream(true)
                        .start();
        String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(proc.waitFor()).as(output).isZero();
        return output;
    }
}
