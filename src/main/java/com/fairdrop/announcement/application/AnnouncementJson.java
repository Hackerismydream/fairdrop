package com.fairdrop.announcement.application;

import com.fairdrop.draw.DrawJson;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;

import org.springframework.stereotype.Component;

import java.time.*;

@Component
class AnnouncementJson {
    private final ObjectMapper mapper;

    AnnouncementJson(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    JsonNode read(String raw) {
        if (raw == null) return null;
        try {
            return mapper.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("公告记录格式损坏", e);
        }
    }

    static String time(LocalDateTime at) {
        return at == null ? null : DrawJson.time(at.toInstant(ZoneOffset.ofHours(8)));
    }
}
