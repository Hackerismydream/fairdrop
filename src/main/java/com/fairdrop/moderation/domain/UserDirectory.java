package com.fairdrop.moderation.domain;

import java.util.*;

public interface UserDirectory {
    record Brief(long id, String nickname, String phoneMasked) {}

    Map<String, Long> idsByPhones(Collection<String> phones);

    Map<Long, Brief> briefs(Collection<Long> ids);
}
