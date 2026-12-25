package com.theblastbeast.properties;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "blastbeast.two-factor")
public record TwoFactorProperties(
        @NotBlank @Size(min = 32) String encryptionKey,
        @NotNull Duration challengeTtl,
        @Min(4) @Max(20) int recoveryCodeCount) {}
