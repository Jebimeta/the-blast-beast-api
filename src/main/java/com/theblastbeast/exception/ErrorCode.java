package com.theblastbeast.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode {

    // Genéricos
    VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "GEN-001", "Datos de entrada inválidos"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "GEN-500", "Error interno del servidor"),

    // Artículos
    ARTICLE_NOT_FOUND(HttpStatus.NOT_FOUND, "ART-001", "Artículo no encontrado"),
    ARTICLE_SLUG_ALREADY_EXISTS(HttpStatus.CONFLICT, "ART-002", "Ya existe un artículo con ese slug"),
    ARTICLE_NOT_PUBLISHED(HttpStatus.GONE, "ART-003", "El artículo ya no está disponible"),
    ARTICLE_REVISION_NOT_FOUND(HttpStatus.NOT_FOUND, "ART-004", "Revisión no encontrada"),
    ARTICLE_NOT_READY(HttpStatus.BAD_REQUEST, "ART-005", "El artículo no está listo para publicarse"),
    ARTICLE_INVALID_STATE(HttpStatus.CONFLICT, "ART-006", "El artículo no está en un estado válido para esta acción"),
    ARTICLE_SCHEDULE_INVALID(HttpStatus.BAD_REQUEST, "ART-007", "La fecha de programación no es válida"),

    // Bandas
    BAND_NOT_FOUND(HttpStatus.NOT_FOUND, "BAND-001", "Banda no encontrada"),
    BAND_SLUG_ALREADY_EXISTS(HttpStatus.CONFLICT, "BAND-002", "Ya existe una banda con ese slug"),
    BAND_IN_USE(HttpStatus.CONFLICT, "BAND-003", "La banda tiene artículos asociados"),

    // Categorías
    CATEGORY_NOT_FOUND(HttpStatus.NOT_FOUND, "CAT-001", "Categoría no encontrada"),
    CATEGORY_SLUG_ALREADY_EXISTS(HttpStatus.CONFLICT, "CAT-002", "Ya existe una categoría con ese slug"),
    CATEGORY_IN_USE(HttpStatus.CONFLICT, "CAT-003", "La categoría tiene artículos asociados"),

    // Etiquetas
    TAG_NOT_FOUND(HttpStatus.NOT_FOUND, "TAG-001", "Etiqueta no encontrada"),
    TAG_SLUG_ALREADY_EXISTS(HttpStatus.CONFLICT, "TAG-002", "Ya existe una etiqueta con ese slug"),

    // Autenticación
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "AUTH-001", "Credenciales incorrectas"),
    TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "AUTH-002", "La sesión ha caducado"),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "AUTH-003", "No tienes permisos para esta operación"),
    AUTH_REQUIRED(HttpStatus.UNAUTHORIZED, "AUTH-004", "Debes iniciar sesión"),
    REFRESH_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "AUTH-005", "La sesión ya no es válida"),
    USER_DISABLED(HttpStatus.FORBIDDEN, "AUTH-006", "La cuenta está desactivada"),
    CURRENT_PASSWORD_INVALID(HttpStatus.BAD_REQUEST, "AUTH-007", "La contraseña actual no es correcta"),
    PASSWORD_REUSE(HttpStatus.BAD_REQUEST, "AUTH-008", "La nueva contraseña debe ser distinta"),
    TOO_MANY_ATTEMPTS(HttpStatus.TOO_MANY_REQUESTS, "AUTH-009", "Demasiados intentos de inicio de sesión"),
    TWO_FACTOR_CHALLENGE_INVALID(HttpStatus.UNAUTHORIZED, "AUTH-010",
            "El reto de verificación no es válido o ha caducado"),
    TWO_FACTOR_CODE_INVALID(HttpStatus.BAD_REQUEST, "AUTH-011", "Código de verificación incorrecto"),
    TWO_FACTOR_ALREADY_ENABLED(HttpStatus.CONFLICT, "AUTH-012",
            "La autenticación en dos pasos ya está activada"),
    TWO_FACTOR_NOT_ENABLED(HttpStatus.CONFLICT, "AUTH-013",
            "La autenticación en dos pasos no está activada"),
    TWO_FACTOR_SETUP_NOT_STARTED(HttpStatus.BAD_REQUEST, "AUTH-014",
            "Primero debes iniciar la configuración en dos pasos"),

    // Agenda
    CONCERT_NOT_FOUND(HttpStatus.NOT_FOUND, "CON-001", "Concierto no encontrado"),

    // Radar de lanzamientos
    RELEASE_NOT_FOUND(HttpStatus.NOT_FOUND, "REL-001", "Lanzamiento no encontrado"),
    RELEASE_BAND_NOT_FOUND(HttpStatus.NOT_FOUND, "REL-002", "La banda indicada no existe"),

    // Portadas de artículos
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "MED-001", "Formato de archivo no admitido"),
    MEDIA_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "MED-002", "El archivo supera el tamaño máximo"),
    MEDIA_NOT_FOUND(HttpStatus.NOT_FOUND, "MED-003", "Portada no encontrada"),
    MEDIA_PROCESSING_ERROR(HttpStatus.BAD_REQUEST, "MED-005", "No se pudo procesar la imagen"),

    // Contactos de prensa
    PRESS_CONTACTS_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "PRESS-001",
            "Los contactos de prensa no están disponibles"),

    // Previsualización
    PREVIEW_LINK_NOT_FOUND(HttpStatus.NOT_FOUND, "PREV-001", "Enlace de previsualización no encontrado"),

    // Invitaciones de redacción
    INVITATION_NOT_FOUND(HttpStatus.NOT_FOUND, "INV-001", "Invitación no encontrada"),
    INVITATION_EXPIRED(HttpStatus.GONE, "INV-002", "La invitación ha caducado"),
    INVITATION_ALREADY_ACCEPTED(HttpStatus.GONE, "INV-003", "La invitación ya fue aceptada"),
    INVITATION_CLOSED(HttpStatus.CONFLICT, "INV-004", "La invitación ya no está disponible"),

    // Perfiles de redacción
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "USER-001", "Perfil no encontrado"),
    USER_EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "USER-002", "Ya existe un perfil con ese correo"),
    USER_SELF_ACTION(HttpStatus.BAD_REQUEST, "USER-003", "No puedes aplicar esta acción a tu propio perfil"),
    USER_PROTECTED(HttpStatus.CONFLICT, "USER-004", "Los perfiles administradores no se pueden eliminar"),
    USER_IN_USE(HttpStatus.CONFLICT, "USER-005", "El perfil tiene contenido asociado"),
    USER_LAST_ADMIN(HttpStatus.CONFLICT, "USER-006", "Debe quedar al menos un administrador activo");

    private final HttpStatus status;
    private final String code;
    private final String title;

    ErrorCode(HttpStatus status, String code, String title) {
        this.status = status;
        this.code = code;
        this.title = title;
    }
}
