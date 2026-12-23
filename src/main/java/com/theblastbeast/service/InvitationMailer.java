package com.theblastbeast.service;

import com.theblastbeast.util.MadridTime;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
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
 *
 * <p>El mensaje va en multipart/alternative: texto plano como alternativa
 * accesible y HTML con la identidad de la marca. Todos los datos variables se
 * escapan antes de entrar en el HTML.
 */
@Slf4j
@Component
public class InvitationMailer {

    static final String DEFAULT_FROM = "no-reply@theblastbeast.com";
    static final String DEFAULT_FROM_NAME = "The Blast Beast";
    static final String SUBJECT = "Invitación para escribir en The Blast Beast";

    private static final Locale SPANISH = Locale.forLanguageTag("es-ES");
    private static final DateTimeFormatter EXPIRES_FORMAT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", SPANISH);

    private static final String HTML_TEMPLATE = """
            <!DOCTYPE html>
            <html lang="es">
            <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta name="color-scheme" content="light">
            <title>Invitación para escribir en The Blast Beast</title>
            </head>
            <body style="margin:0;padding:0;background-color:#f4f4f5;color:#27272a;font-family:Arial,Helvetica,sans-serif;">
            <div style="display:none;max-height:0;overflow:hidden;opacity:0;color:transparent;">{{preheader}}</div>
            <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="background-color:#f4f4f5;">
              <tr>
                <td align="center" style="padding:32px 16px;">
                  <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="max-width:600px;background-color:#ffffff;border:1px solid #e4e4e7;border-radius:8px;">
                    <tr>
                      <td style="padding:28px 32px;background-color:#111111;border-bottom:4px solid #e5a000;border-radius:8px 8px 0 0;">
                        <h1 style="margin:0;font-family:Arial,Helvetica,sans-serif;font-size:22px;line-height:1.2;letter-spacing:2px;color:#ffffff;">THE BLAST BEAST</h1>
                      </td>
                    </tr>
                    <tr>
                      <td style="padding:32px;font-family:Arial,Helvetica,sans-serif;font-size:16px;line-height:1.6;color:#27272a;">
                        <p style="margin:0 0 16px;">{{greeting}}</p>
                        <p style="margin:0 0 16px;">Te han invitado a escribir en <strong>The Blast Beast</strong> como redactor. Abre el enlace para crear tu contraseña y activar tu cuenta:</p>
                        <table role="presentation" cellpadding="0" cellspacing="0" border="0" style="margin:24px auto;">
                          <tr>
                            <td align="center" style="background-color:#e5a000;border-radius:4px;">
                              <a href="{{url}}" style="display:inline-block;padding:14px 28px;font-family:Arial,Helvetica,sans-serif;font-size:16px;font-weight:bold;line-height:1.2;color:#111111;text-decoration:none;">Crear mi cuenta</a>
                            </td>
                          </tr>
                        </table>
                        <p style="margin:0 0 8px;font-size:14px;line-height:1.5;color:#52525b;">Si el botón no funciona, copia este enlace en tu navegador:</p>
                        <p style="margin:0 0 20px;font-size:14px;line-height:1.5;word-break:break-all;"><a href="{{url}}" style="color:#111111;">{{url}}</a></p>
                        {{expiry}}
                        <p style="margin:0;font-size:14px;line-height:1.5;color:#52525b;">Si no esperabas esta invitación, puedes ignorar este mensaje.</p>
                      </td>
                    </tr>
                    <tr>
                      <td style="padding:18px 32px;border-top:1px solid #e4e4e7;font-family:Arial,Helvetica,sans-serif;font-size:12px;line-height:1.5;color:#71717a;">
                        Este mensaje se ha enviado automáticamente por una invitación del equipo de The Blast Beast. No respondas a este correo.
                      </td>
                    </tr>
                  </table>
                </td>
              </tr>
            </table>
            </body>
            </html>
            """;

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final String from;
    private final String fromName;
    private final boolean configured;

    public InvitationMailer(
            ObjectProvider<JavaMailSender> mailSenderProvider,
            @Value("${blastbeast.mail.from:no-reply@theblastbeast.com}") String from,
            @Value("${blastbeast.mail.from-name:The Blast Beast}") String fromName,
            @Value("${spring.mail.host:}") String host) {
        this.mailSenderProvider = mailSenderProvider;
        this.from = StringUtils.hasText(from) ? from.trim() : DEFAULT_FROM;
        this.fromName = StringUtils.hasText(fromName) ? fromName.trim() : DEFAULT_FROM_NAME;
        this.configured = StringUtils.hasText(host);
    }

    public boolean sendInvitation(String to, String displayName, String url,
            OffsetDateTime expiresAt) {
        if (!configured) {
            log.debug("INIT - InvitationMailer -> sendInvitation() - sin SMTP configurado");
            return false;
        }
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        if (sender == null) {
            log.warn("No se pudo enviar la invitación a {}: no hay JavaMailSender disponible",
                    to);
            return false;
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, "UTF-8");
            helper.setFrom(from, fromName);
            helper.setTo(to);
            helper.setSubject(SUBJECT);
            String name = StringUtils.hasText(displayName) ? displayName.trim() : null;
            String expiry = formatExpiry(expiresAt);
            message.setContent(alternativePart(
                    buildText(name, url, expiry), buildHtml(name, url, expiry)));
            message.saveChanges();
            sender.send(message);
            log.info("Invitación enviada por correo a {}", to);
            return true;
        } catch (Exception exception) {
            log.warn("No se pudo enviar la invitación a {}: {}", to, exception.getMessage());
            return false;
        }
    }

    private MimeMultipart alternativePart(String text, String html) throws MessagingException {
        MimeBodyPart textPart = new MimeBodyPart();
        textPart.setText(text, "UTF-8");
        MimeBodyPart htmlPart = new MimeBodyPart();
        htmlPart.setContent(html, "text/html; charset=UTF-8");
        MimeMultipart alternative = new MimeMultipart("alternative");
        alternative.addBodyPart(textPart);
        alternative.addBodyPart(htmlPart);
        return alternative;
    }

    private String formatExpiry(OffsetDateTime expiresAt) {
        if (expiresAt == null) {
            return null;
        }
        return EXPIRES_FORMAT.format(expiresAt.atZoneSameInstant(MadridTime.ZONE))
                + " (hora de Madrid)";
    }

    private String buildText(String name, String url, String expiry) {
        StringBuilder text = new StringBuilder();
        text.append(greeting(name, false)).append("\n\n")
                .append("Te han invitado a escribir en The Blast Beast como redactor.\n")
                .append("Abre este enlace para crear tu contraseña y activar tu cuenta:\n\n")
                .append(url).append("\n\n");
        if (expiry != null) {
            text.append("El enlace caduca el ").append(expiry).append(".\n");
        }
        text.append("Si no esperabas esta invitación, puedes ignorar este mensaje.\n");
        return text.toString();
    }

    private String buildHtml(String name, String url, String expiry) {
        String safeUrl = escapeHtml(url);
        String expiryHtml = expiry == null ? ""
                : "<p style=\"margin:0 0 8px;\">El enlace caduca el <strong>"
                        + escapeHtml(expiry) + "</strong>.</p>";
        String preheader = expiry == null
                ? "Invitación para escribir en The Blast Beast."
                : "Invitación para escribir en The Blast Beast. Caduca el " + expiry + ".";
        return HTML_TEMPLATE
                .replace("{{preheader}}", escapeHtml(preheader))
                .replace("{{url}}", safeUrl)
                .replace("{{expiry}}", expiryHtml)
                .replace("{{greeting}}", greeting(name, true));
    }

    private String greeting(String name, boolean html) {
        if (name == null) {
            return "Hola:";
        }
        return html
                ? "Hola, <strong>" + escapeHtml(name) + "</strong>:"
                : "Hola, " + name + ":";
    }

    private String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
