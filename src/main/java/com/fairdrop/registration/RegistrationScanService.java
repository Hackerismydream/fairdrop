package com.fairdrop.registration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RegistrationScanService {
    private final RegistrationCursor registrations;

    RegistrationScanService(RegistrationCursor registrations) {
        this.registrations = registrations;
    }

    /** 游标占用调用方的事务连接，回调须在内存中处理登记。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void scan(long dropId, Consumer<ScannedRegistration> consumer) {
        try (var cursor = registrations.scan(dropId)) {
            cursor.forEach(consumer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
