package com.fairdrop.moderation.interfaces;

import com.fairdrop.moderation.application.PostDispatchService;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
@Component
public class PostDispatchJob {
    private final PostDispatchService service;
    public PostDispatchJob(PostDispatchService service){this.service=service;}
    @Scheduled(fixedDelayString="${fairdrop.moderation.relay.interval}") void dispatch(){service.schedule();}
}
