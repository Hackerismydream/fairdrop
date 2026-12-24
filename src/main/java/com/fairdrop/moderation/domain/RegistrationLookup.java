package com.fairdrop.moderation.domain;

import java.util.*;

public interface RegistrationLookup {
    Set<Long> registeredAmong(long drop, Collection<Long> ids);
}
