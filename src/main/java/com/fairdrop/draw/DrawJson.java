package com.fairdrop.draw;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.format.DateTimeFormatter;

public final class DrawJson {
    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                    .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .build();
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSxxx")
                    .withZone(DropConfigSnapshot.OFFSET);

    private DrawJson() {}

    public static String canonical(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String time(Instant instant) {
        return TIME.format(instant);
    }

    static <T> T parse(String raw, Class<T> type) {
        try {
            return JSON.readValue(raw, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("公示 JSON 格式无效", e);
        }
    }
}
