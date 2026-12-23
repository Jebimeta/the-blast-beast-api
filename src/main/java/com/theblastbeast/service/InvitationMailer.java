package com.theblastbeast.service;

import jakarta.mail.internet.MimeMessage;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Envía las invitaciones por SMTP cuando hay servidor configurado
 * ({@code spring.mail.host}). Si no lo hay o el envío falla, devuelve
 * {@code false} para que el servicio entregue el enlace en modo manual.
 */
@Slf4j
@Component
public class InvitationMailer {

    private static final DateTimeFormatter EXPIRES_FORMAT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", new Locale("es", "ES"));

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final String from;
    private final boolean configured;

    public InvitationMailer(
            ObjectProvider<JavaMailSender> mailSenderProvider,
            @Value("${blastbeast.mail.from:no-reply@theblastbeast.com}") String from,
            @Value("${spring.mail.host:}") String host) {
        this.mailSenderProvider = mailSenderProvider;
        this.from = StringUtils.hasText(from) ? from.trim() : "no-reply@theblastbeast.com";
        this.configured = StringUtils.hasText(host);
    }

    public boolean sendInvitation(String to, String displayName, String url,
            OffsetDateTime expiresAt) {
        if (!configured) {
            log.debug("INIT - InvitationMailer -> sendInvitation() - sin SMTP configurado");
            return false;
        }
        try {
            MimeMessage message = mailSenderProvider.getObject().createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject("Invitación para escribir en The Blast Beast");
            helper.setText(buildBody(displayName, url, expiresAt), false);
            mailSenderProvider.getObject().send(message);
            log.info("Invitación enviada por correo a {}", to);
            return true;
        } catch (Exception exception) {
            log.warn("No se pudo enviar la invitación a {}: {}", to, exception.getMessage());
            return false;
        }
    }

    private String buildBody(String displayName, String url, OffsetDateTime expiresAt) {
        String expiry = expiresAt == null ? "" : EXPIRES_FORMAT.format(expiresAt);
        return "Hola, " + displayName + ":\n\n"
                + "Te han invitado a escribir en The Blast Beast como redactor.\n"
                + "Abre este enlace para crear tu contraseña y activar tu cuenta:\n\n"
                + url + "\n\n"
                + "El enlace caduca el " + expiry + ".\n"
                + "Si no esperabas esta invitación, puedes ignorar este mensaje.\n";
    }
}
