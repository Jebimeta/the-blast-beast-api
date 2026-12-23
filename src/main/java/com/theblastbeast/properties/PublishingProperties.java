package com.theblastbeast.properties;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "blastbeast.publishing")
public record PublishingProperties(boolean enabled, @NotNull Duration checkInterval) {}
