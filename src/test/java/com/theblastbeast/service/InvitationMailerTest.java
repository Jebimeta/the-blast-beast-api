package com.theblastbeast.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theblastbeast.support.MailTestUtils;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.time.OffsetDateTime;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

@ExtendWith(MockitoExtension.class)
@DisplayName("Correo de invitaciones")
class InvitationMailerTest {

    private static final String HOST = "smtp.theblastbeast.test";
    private static final String TO = "redactor@theblastbeast.test";
    private static final String URL = "https://theblastbeast.test/admin/invitar/abc_DEF-123";

    @Mock
    private ObjectProvider<JavaMailSender> provider;

    @Mock
    private JavaMailSender mailSender;

    @Test
    @DisplayName("sin SMTP configurado no intenta enviar y devuelve false")
    void sinSmtpConfiguradoDevuelveFalse() {
        InvitationMailer mailer = new InvitationMailer(
                provider, "no-reply@theblastbeast.test", "The Blast Beast", "   ");

        boolean sent = mailer.sendInvitation(TO, "Redactor", URL,
                OffsetDateTime.parse("2026-12-23T17:30:00Z"));

        assertThat(sent).isFalse();
        verifyNoInteractions(provider, mailSender);
    }

    @Test
    @DisplayName("si no hay JavaMailSender disponible devuelve false sin lanzar error")
    void sinJavaMailSenderDisponibleDevuelveFalse() {
        when(provider.getIfAvailable()).thenReturn(null);
        InvitationMailer mailer = new InvitationMailer(
                provider, "no-reply@theblastbeast.test", "The Blast Beast", HOST);

        boolean sent = mailer.sendInvitation(TO, "Redactor", URL,
                OffsetDateTime.parse("2026-12-23T17:30:00Z"));

        assertThat(sent).isFalse();
        verify(provider).getIfAvailable();
        verifyNoInteractions(mailSender);
    }

    @Test
    @DisplayName("envía texto plano y HTML con marca, enlace y caducidad en hora de Madrid")
    void enviaHtmlYTextoConFechaDeMadrid() throws Exception {
        stubMailSender();
        InvitationMailer mailer = new InvitationMailer(
                provider, "no-reply@theblastbeast.com", "The Blast Beast", HOST);
        String name = "Redactor <Nuevo> & 'Amigos' \"Pro\" {{url}}";

        boolean sent = mailer.sendInvitation(TO, name, URL,
                OffsetDateTime.parse("2026-12-23T17:30:00Z"));

        assertThat(sent).isTrue();
        MimeMessage message = captureSentMessage();
        assertThat(message.getSubject()).isEqualTo(InvitationMailer.SUBJECT);
        assertThat(message.getAllRecipients())
                .extracting(Object::toString)
                .containsExactly(TO);
        InternetAddress from = (InternetAddress) message.getFrom()[0];
        assertThat(from.getAddress()).isEqualTo("no-reply@theblastbeast.com");
        assertThat(from.getPersonal()).isEqualTo("The Blast Beast");
        assertThat(MailTestUtils.hasMultipart(message, "alternative")).isTrue();

        String text = MailTestUtils.body(message, "text/plain");
        assertThat(text)
                .startsWith("Hola, " + name + ":\n\n")
                .contains("Te han invitado a escribir en The Blast Beast como redactor.")
                .contains(URL)
                .contains("El enlace caduca el 23/12/2026 18:30 (hora de Madrid).")
                .doesNotContain("<!DOCTYPE html>")
                .doesNotContain("<strong>");

        String html = MailTestUtils.body(message, "text/html");
        assertThat(html)
                .contains("lang=\"es\"")
                .contains("THE BLAST BEAST")
                .contains("Hola, <strong>Redactor &lt;Nuevo&gt; &amp; &#39;Amigos&#39; "
                        + "&quot;Pro&quot; {{url}}</strong>:")
                .contains("href=\"" + URL + "\"")
                .contains("Crear mi cuenta")
                .contains("El enlace caduca el <strong>23/12/2026 18:30 (hora de Madrid)</strong>.")
                .contains("Si no esperabas esta invitación, puedes ignorar este mensaje.")
                .doesNotContain("<Nuevo>")
                .doesNotContain("{{preheader}}", "{{greeting}}", "{{expiry}}",
                        "href=\"{{url}}\"");
    }

    @Test
    @DisplayName("aplica el horario de verano de Madrid y respeta el remitente configurado")
    void horarioDeVeranoYRemitentePersonalizado() throws Exception {
        stubMailSender();
        InvitationMailer mailer = new InvitationMailer(
                provider, "  invitaciones@theblastbeast.test  ", "  Sala de Prensa  ", HOST);

        boolean sent = mailer.sendInvitation(TO, "Redactor", URL,
                OffsetDateTime.parse("2026-07-01T10:00:00Z"));

        assertThat(sent).isTrue();
        MimeMessage message = captureSentMessage();
        InternetAddress from = (InternetAddress) message.getFrom()[0];
        assertThat(from.getAddress()).isEqualTo("invitaciones@theblastbeast.test");
        assertThat(from.getPersonal()).isEqualTo("Sala de Prensa");
        assertThat(MailTestUtils.body(message, "text/plain"))
                .contains("El enlace caduca el 01/07/2026 12:00 (hora de Madrid).");
        assertThat(MailTestUtils.body(message, "text/html"))
                .contains("El enlace caduca el <strong>01/07/2026 12:00 (hora de Madrid)</strong>.");
    }

    @Test
    @DisplayName("usa el remitente por defecto si faltan la dirección o el nombre")
    void remitentePorDefecto() throws Exception {
        stubMailSender();
        InvitationMailer mailer = new InvitationMailer(provider, "  ", "  ", HOST);

        boolean sent = mailer.sendInvitation(TO, "Redactor", URL,
                OffsetDateTime.parse("2026-12-23T17:30:00Z"));

        assertThat(sent).isTrue();
        InternetAddress from = (InternetAddress) captureSentMessage().getFrom()[0];
        assertThat(from.getAddress()).isEqualTo(InvitationMailer.DEFAULT_FROM);
        assertThat(from.getPersonal()).isEqualTo(InvitationMailer.DEFAULT_FROM_NAME);
    }

    @Test
    @DisplayName("sin nombre usa saludo genérico, escapa la URL y omite la caducidad si falta")
    void saludoGenericoSinCaducidadYEscapeDeUrl() throws Exception {
        stubMailSender();
        InvitationMailer mailer = new InvitationMailer(
                provider, "no-reply@theblastbeast.com", "The Blast Beast", HOST);
        String url = "https://theblastbeast.test/admin/invitar/token?a=1&b=2";

        boolean sent = mailer.sendInvitation(TO, "   ", url, null);

        assertThat(sent).isTrue();
        MimeMessage message = captureSentMessage();
        String text = MailTestUtils.body(message, "text/plain");
        assertThat(text)
                .startsWith("Hola:\n\n")
                .contains(url)
                .doesNotContain("caduca");
        String html = MailTestUtils.body(message, "text/html");
        assertThat(html)
                .contains(">Hola:</p>")
                .contains("href=\"https://theblastbeast.test/admin/invitar/token?a=1&amp;b=2\"")
                .doesNotContain("caduca")
                .doesNotContain("{{");
    }

    @Test
    @DisplayName("si el SMTP falla devuelve false para que el servicio use el enlace manual")
    void siElSmtpFallaDevuelveFalse() throws Exception {
        stubMailSender();
        doThrow(new MailSendException("conexión rechazada"))
                .when(mailSender).send(any(MimeMessage.class));
        InvitationMailer mailer = new InvitationMailer(
                provider, "no-reply@theblastbeast.com", "The Blast Beast", HOST);

        boolean sent = mailer.sendInvitation(TO, "Redactor", URL,
                OffsetDateTime.parse("2026-12-23T17:30:00Z"));

        assertThat(sent).isFalse();
        verify(mailSender).send(any(MimeMessage.class));
    }

    private void stubMailSender() throws Exception {
        when(provider.getIfAvailable()).thenReturn(mailSender);
        when(mailSender.createMimeMessage()).thenAnswer(invocation ->
                new MimeMessage(Session.getInstance(new Properties())));
    }

    private MimeMessage captureSentMessage() {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        return captor.getValue();
    }
}
