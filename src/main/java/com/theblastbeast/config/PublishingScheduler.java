package com.theblastbeast.config;

import com.theblastbeast.service.ScheduledPublishingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(
        prefix = "blastbeast.publishing",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class PublishingScheduler {

    private final ScheduledPublishingService scheduledPublishingService;

    @Scheduled(fixedDelayString = "${blastbeast.publishing.check-interval:PT1M}")
    public void publishDue() {
        try {
            scheduledPublishingService.publishDue();
        } catch (RuntimeException exception) {
            log.error("INIT - PublishingScheduler -> publishDue() - error inesperado", exception);
        }
    }
}
