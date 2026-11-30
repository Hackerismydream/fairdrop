package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.RegistrationLookup;
import com.fairdrop.registration.RegistrationLookupService;

import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class RegistrationLookupAdapter implements RegistrationLookup {
    private final RegistrationLookupService service;

    public RegistrationLookupAdapter(RegistrationLookupService service) {
        this.service = service;
    }

    public Set<Long> registeredAmong(long drop, Collection<Long> ids) {
        return service.registeredAmong(drop, ids);
    }
}
