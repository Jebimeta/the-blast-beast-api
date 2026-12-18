package com.theblastbeast.service;

import java.text.Normalizer;
import java.util.Locale;
import org.springframework.util.StringUtils;

/**
 * Catálogo cerrado de géneros del radar de lanzamientos.
 *
 * <p>La web pública ofrece estos 16 géneros en un desplegable con «Todos» por
 * defecto, y el panel editorial obliga a elegir uno del catálogo para mantener
 * las facetas y los filtros públicos consistentes.
 */
public enum ReleaseGenre {

    HEAVY_METAL("heavy-metal", "Heavy Metal"),
    HARD_ROCK("hard-rock", "Hard Rock"),
    POWER_METAL("power-metal", "Power Metal"),
    PROGRESSIVE_METAL("metal-progresivo", "Metal Progresivo"),
    SYMPHONIC_METAL("metal-sinfonico", "Metal Sinfónico"),
    THRASH_METAL("thrash-metal", "Thrash Metal"),
    DEATH_METAL("death-metal", "Death Metal"),
    BLACK_METAL("black-metal", "Black Metal"),
    DOOM_METAL("doom-metal", "Doom Metal"),
    GROOVE_METAL("groove-metal", "Groove Metal"),
    NU_METAL("nu-metal", "Nu Metal"),
    METALCORE("metalcore", "MetalCore"),
    INDUSTRIAL_METAL("metal-industrial", "Metal Industrial"),
    FOLK_METAL("folk-metal", "Folk Metal"),
    GOTHIC_METAL("metal-gotico", "Metal Gótico"),
    GRINDCORE("grindcore", "GrindCore");

    private final String slug;
    private final String label;

    ReleaseGenre(String slug, String label) {
        this.slug = slug;
        this.label = label;
    }

    public String slug() {
        return slug;
    }

    public String label() {
        return label;
    }

    /**
     * Resuelve un género por slug o etiqueta, sin distinguir mayúsculas ni
     * acentos. También acepta los slugs y etiquetas heredados del seed anterior.
     */
    public static ReleaseGenre fromValue(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String normalized = normalize(value);
        normalized = switch (normalized) {
            case "progressive-metal" -> "metal-progresivo";
            case "symphonic-metal" -> "metal-sinfonico";
            case "progressive-death-metal" -> "death-metal";
            default -> normalized;
        };
        for (ReleaseGenre genre : values()) {
            if (genre.slug.equals(normalized) || normalize(genre.label).equals(normalized)) {
                return genre;
            }
        }
        return null;
    }

    public static String slugFor(String value) {
        ReleaseGenre genre = fromValue(value);
        return genre == null ? null : genre.slug();
    }

    public static String labelForSlug(String slug) {
        if (!StringUtils.hasText(slug)) {
            return null;
        }
        for (ReleaseGenre genre : values()) {
            if (genre.slug.equals(slug)) {
                return genre.label();
            }
        }
        return null;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
    }
}
