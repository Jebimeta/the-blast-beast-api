package com.theblastbeast.properties;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "blastbeast.ticketmaster")
public record TicketmasterProperties(
        boolean enabled,
        String apiKey,
        String baseUrl,
        String countryCode,
        String locale,
        List<String> classificationNames,
        List<String> allowedGenres,
        String syncCron,
        int syncDays,
        int windowDays,
        int pageSize,
        int maxPagesPerWindow,
        int maxAttempts,
        Duration requestInterval) {

    private static final List<String> DEFAULT_CLASSIFICATIONS = List.of("Metal", "Hard Rock");
    private static final List<String> DEFAULT_GENRES = List.of("metal", "hard-rock");

    public TicketmasterProperties {
        classificationNames = normalize(classificationNames, DEFAULT_CLASSIFICATIONS);
        allowedGenres = normalize(allowedGenres, DEFAULT_GENRES).stream()
                .map(value -> value.toLowerCase(Locale.ROOT))
                .toList();
    }

    private static List<String> normalize(List<String> values, List<String> defaults) {
        if (values == null) {
            return defaults;
        }
        List<String> cleaned = values.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        return cleaned.isEmpty() ? defaults : cleaned;
    }
}
