package com.fairdrop.ai.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record PromptTemplate(
        String id,
        String version,
        String sha256,
        String system,
        String user,
        Function<JsonNode, String> validationError) {
    private static final Pattern VARIABLE = Pattern.compile("\\{\\{(\\w+)}}");

    public List<ModelClient.Message> render(Map<String, String> variables) {
        String rendered =
                VARIABLE.matcher(user)
                        .replaceAll(
                                match -> {
                                    String value = variables.get(match.group(1));
                                    if (value == null)
                                        throw new IllegalArgumentException(
                                                "缺少提示词变量 " + match.group(1));
                                    return Matcher.quoteReplacement(
                                            value.replace("<<<正文开始>>>", "<<<已移除>>>")
                                                    .replace("<<<正文结束>>>", "<<<已移除>>>"));
                                });
        return List.of(
                new ModelClient.Message("system", system),
                new ModelClient.Message("user", rendered));
    }
}
