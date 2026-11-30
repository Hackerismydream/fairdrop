package com.fairdrop.draw;

import com.fairdrop.registration.RegistrationScanService;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

@Component
class RegistrationEntrySource implements EntrySource {
    private final RegistrationScanService registrations;

    RegistrationEntrySource(RegistrationScanService registrations) {
        this.registrations = registrations;
    }

    @Override
    public void read(long dropId, Consumer<Registration> consumer) {
        registrations.scan(dropId, row -> consumer.accept(new Registration(row.userId(), row.skuId())));
    }
}
