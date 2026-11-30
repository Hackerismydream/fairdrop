package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.UserDirectory;
import com.fairdrop.user.UserService;

import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class UserDirectoryAdapter implements UserDirectory {
    private final UserService users;

    public UserDirectoryAdapter(UserService users) {
        this.users = users;
    }

    public Map<String, Long> idsByPhones(Collection<String> phones) {
        return users.idsByPhones(phones);
    }

    public Map<Long, Brief> briefs(Collection<Long> ids) {
        var map = new HashMap<Long, Brief>();
        users.briefs(ids)
                .forEach((k, v) -> map.put(k, new Brief(k, v.nickname(), v.phoneMasked())));
        return map;
    }
}
