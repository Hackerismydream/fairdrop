package com.fairdrop.draw;

import com.fairdrop.drop.PublishHook;
import com.fairdrop.drop.PublishingDrop;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(100)
class DrawPinHook implements PublishHook {
    private final DrawConfiguration configuration;

    DrawPinHook(DrawConfiguration configuration) {
        this.configuration = configuration;
    }

    @Override
    public void onPublishing(PublishingDrop drop) {
        configuration.pin(drop);
    }
}
