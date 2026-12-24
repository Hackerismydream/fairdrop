package com.fairdrop.ai.infrastructure;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Component
public class FilePromptCatalog implements PromptCatalog {
    private final Map<String, PromptTemplate> templates = new TreeMap<>();

    public FilePromptCatalog(AiProperties config, ObjectMapper json) throws IOException {
        JsonNode lock = json.readTree(resource("prompts/LOCK.json"));
        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        for (var entry : config.prompts().entrySet()) {
            String id = entry.getKey();
            String version = entry.getValue();
            byte[] prompt = resource("prompts/" + id + "/" + version + ".md");
            byte[] schema = resource("schemas/" + id + "-" + version + ".schema.json");
            JsonNode hashes = lock.path(id + "@" + version);
            if (!sha256(prompt).equals(hashes.path("prompt").asText())
                    || !sha256(schema).equals(hashes.path("schema").asText()))
                throw new IllegalStateException("提示词或 Schema 与锁文件不符 " + id + "@" + version);
            String[] parts =
                    new String(prompt, StandardCharsets.UTF_8)
                            .strip()
                            .split("(?m)^## user\\s*\n", -1);
            if (parts.length != 2 || !parts[0].startsWith("## system\n"))
                throw new IllegalStateException("提示词缺少 system/user 分段 " + id);
            Schema validator = registry.getSchema(json.readTree(schema));
            templates.put(
                    id,
                    new PromptTemplate(
                            id,
                            version,
                            sha256(prompt),
                            parts[0].substring(10).strip(),
                            parts[1].strip(),
                            node ->
                                    validator.validate(node).stream()
                                            .findFirst()
                                            .map(
                                                    error ->
                                                            error.getSchemaLocation()
                                                                    + " "
                                                                    + error.getKeyword())
                                            .orElse(null)));
        }
    }

    private static byte[] resource(String path) throws IOException {
        return new ClassPathResource("ai/" + path).getContentAsByteArray();
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Override
    public PromptTemplate get(String id) {
        PromptTemplate template = templates.get(id);
        if (template == null) throw new IllegalArgumentException("未配置提示词 " + id);
        return template;
    }

    @Override
    public Collection<PromptTemplate> active() {
        return List.copyOf(templates.values());
    }
}
