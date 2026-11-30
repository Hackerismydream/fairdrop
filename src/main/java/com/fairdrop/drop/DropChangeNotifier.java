package com.fairdrop.drop;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
public class DropChangeNotifier {
    public record Drawn(long dropId) {}

    private final ApplicationEventPublisher events;

    public DropChangeNotifier(ApplicationEventPublisher events) {
        this.events = events;
    }

    public void drawn(long dropId) {
        events.publishEvent(new Drawn(dropId));
    }
}
