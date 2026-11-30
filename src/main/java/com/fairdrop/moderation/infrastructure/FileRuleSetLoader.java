package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.*;
import com.fasterxml.jackson.databind.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.security.MessageDigest;
import java.util.*;

@Component
public class FileRuleSetLoader implements RuleCatalog {
    private final Map<String, RuleEngine> engines = new HashMap<>();
    private final String current;

    public FileRuleSetLoader(
            ResourceLoader loader,
            ObjectMapper mapper,
            @Value("${fairdrop.moderation.rules-directory:classpath:moderation/rules/}") String dir,
            @Value("${fairdrop.moderation.rules-version:v1}") String current)
            throws Exception {
        this.current = current;
        var json = mapper.copy().setPropertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE);
        var lock = mapper.readTree(loader.getResource(dir + "LOCK.json").getContentAsByteArray());
        var entries = lock.fields();
        while (entries.hasNext()) {
            var entry = entries.next();
            byte[] bytes =
                    loader.getResource(dir + entry.getKey() + ".yaml").getContentAsByteArray();
            if (!HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
                    .equals(entry.getValue().asText()))
                throw new IllegalStateException("规则文件与锁不符：" + entry.getKey());
            var rules =
                    json.convertValue(
                            new Yaml().load(new java.io.ByteArrayInputStream(bytes)),
                            RuleSet.class);
            if (!rules.version().equals(entry.getKey())) throw new IllegalStateException("规则版本不匹配");
            engines.put(entry.getKey(), new RuleEngine(rules));
        }
        get(current);
    }

    public String currentVersion() {
        return current;
    }

    public RuleEngine get(String version) {
        return Objects.requireNonNull(engines.get(version), "未配置规则版本 " + version);
    }
}
