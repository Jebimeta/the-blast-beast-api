package com.theblastbeast.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Catálogo de géneros del radar")
class ReleaseGenreTest {

    @Test
    @DisplayName("contiene los 16 géneros del desplegable con sus slugs y etiquetas")
    void catalogoCompleto() {
        assertThat(ReleaseGenre.values()).hasSize(16);
        assertThat(ReleaseGenre.values()).extracting(ReleaseGenre::label).containsExactly(
                "Heavy Metal",
                "Hard Rock",
                "Power Metal",
                "Metal Progresivo",
                "Metal Sinfónico",
                "Thrash Metal",
                "Death Metal",
                "Black Metal",
                "Doom Metal",
                "Groove Metal",
                "Nu Metal",
                "MetalCore",
                "Metal Industrial",
                "Folk Metal",
                "Metal Gótico",
                "GrindCore");
        assertThat(ReleaseGenre.values()).extracting(ReleaseGenre::slug).containsExactly(
                "heavy-metal",
                "hard-rock",
                "power-metal",
                "metal-progresivo",
                "metal-sinfonico",
                "thrash-metal",
                "death-metal",
                "black-metal",
                "doom-metal",
                "groove-metal",
                "nu-metal",
                "metalcore",
                "metal-industrial",
                "folk-metal",
                "metal-gotico",
                "grindcore");
    }

    @Test
    @DisplayName("resuelve por slug o etiqueta sin distinguir mayúsculas ni acentos")
    void resuelvePorSlugOEtiqueta() {
        assertThat(ReleaseGenre.fromValue("heavy-metal")).isEqualTo(ReleaseGenre.HEAVY_METAL);
        assertThat(ReleaseGenre.fromValue("Heavy Metal")).isEqualTo(ReleaseGenre.HEAVY_METAL);
        assertThat(ReleaseGenre.fromValue("heavy metal")).isEqualTo(ReleaseGenre.HEAVY_METAL);
        assertThat(ReleaseGenre.fromValue("Metal Progresivo"))
                .isEqualTo(ReleaseGenre.PROGRESSIVE_METAL);
        assertThat(ReleaseGenre.fromValue("metal sinfonico"))
                .isEqualTo(ReleaseGenre.SYMPHONIC_METAL);
        assertThat(ReleaseGenre.fromValue("Metal Gótico")).isEqualTo(ReleaseGenre.GOTHIC_METAL);
        assertThat(ReleaseGenre.fromValue("MetalCore")).isEqualTo(ReleaseGenre.METALCORE);
        assertThat(ReleaseGenre.fromValue("metalcore")).isEqualTo(ReleaseGenre.METALCORE);
        assertThat(ReleaseGenre.fromValue("GrindCore")).isEqualTo(ReleaseGenre.GRINDCORE);
    }

    @Test
    @DisplayName("acepta los slugs heredados y rechaza valores vacíos o desconocidos")
    void aliasHeredadosYValidacion() {
        assertThat(ReleaseGenre.fromValue("progressive-metal"))
                .isEqualTo(ReleaseGenre.PROGRESSIVE_METAL);
        assertThat(ReleaseGenre.fromValue("symphonic-metal"))
                .isEqualTo(ReleaseGenre.SYMPHONIC_METAL);
        assertThat(ReleaseGenre.fromValue("progressive-death-metal"))
                .isEqualTo(ReleaseGenre.DEATH_METAL);
        assertThat(ReleaseGenre.fromValue("Thrash metal")).isEqualTo(ReleaseGenre.THRASH_METAL);
        assertThat(ReleaseGenre.fromValue(null)).isNull();
        assertThat(ReleaseGenre.fromValue("  ")).isNull();
        assertThat(ReleaseGenre.fromValue("Reguetón")).isNull();
        assertThat(ReleaseGenre.slugFor("Metal Progresivo")).isEqualTo("metal-progresivo");
        assertThat(ReleaseGenre.slugFor("desconocido")).isNull();
        assertThat(ReleaseGenre.labelForSlug("metal-sinfonico")).isEqualTo("Metal Sinfónico");
        assertThat(ReleaseGenre.labelForSlug("desconocido")).isNull();
        assertThat(ReleaseGenre.labelForSlug(null)).isNull();
    }
}
