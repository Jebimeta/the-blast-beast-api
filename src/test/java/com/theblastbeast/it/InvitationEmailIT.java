package com.theblastbeast.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theblastbeast.domain.vo.AdminInvitation;
import com.theblastbeast.domain.vo.InvitationCreatedResponse;
import com.theblastbeast.domain.vo.InvitationDelivery;
import com.theblastbeast.domain.vo.InvitationInfo;
import com.theblastbeast.support.MailTestUtils;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@TestPropertySource(properties = {
        "spring.mail.host=localhost",
        "spring.mail.port=3025",
        "spring.mail.username=",
        "spring.mail.password=",
        "spring.mail.properties.mail.smtp.auth=false",
        "spring.mail.properties.mail.smtp.starttls.enable=false"
})
@DisplayName("Redacción: invitaciones por correo SMTP")
class InvitationEmailIT extends AbstractIntegrationTest {

    @MockitoBean
    private JavaMailSender mailSender;

    @BeforeEach
    void stubMailSender() throws Exception {
        seedAdmin();
        when(mailSender.createMimeMessage()).thenAnswer(invocation ->
                new MimeMessage(Session.getInstance(new Properties())));
    }

    @Test
    @DisplayName("envía la invitación por correo y el enlace del mensaje sirve para aceptarla")
    void enviaInvitacionPorCorreo() throws Exception {
        String token = loginAsAdmin();
        String email = "redactor.email@theblastbeast.com";

        ResponseEntity<InvitationCreatedResponse> response =
                invite(token, "Redactor Email", email);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        InvitationCreatedResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.getDelivery()).isEqualTo(InvitationDelivery.EMAIL);
        assertThat(body.getInvitationUrl()).isNull();

        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage message = captor.getValue();
        assertThat(message.getSubject())
                .isEqualTo("Invitación para escribir en The Blast Beast");
        assertThat(message.getAllRecipients())
                .extracting(Object::toString)
                .containsExactly(email);

        String text = MailTestUtils.body(message, "text/plain");
        String html = MailTestUtils.body(message, "text/html");
        assertThat(text).contains("Redactor Email");
        assertThat(html).contains("<strong>Redactor Email</strong>");

        String url = extractUrl(text);
        assertThat(url).startsWith("https://theblastbeast.test/admin/invitar/");
        assertThat(html).contains("href=\"" + url + "\"");

        String rawToken = url.substring(url.lastIndexOf('/') + 1);
        ResponseEntity<InvitationInfo> info = rest.getForEntity(
                "/api/v1/auth/invitations/" + rawToken, InvitationInfo.class);
        assertThat(info.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(info.getBody()).isNotNull();
        assertThat(info.getBody().getEmail()).isEqualTo(email);
    }

    @Test
    @DisplayName("si el SMTP falla devuelve el enlace manual y la invitación queda pendiente")
    void fallbackManualSiFallaElSmtp() throws Exception {
        doThrow(new MailSendException("SMTP no disponible"))
                .when(mailSender).send(any(MimeMessage.class));
        String token = loginAsAdmin();
        String email = "fallback@theblastbeast.com";

        ResponseEntity<InvitationCreatedResponse> response =
                invite(token, "Redactor Fallback", email);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        InvitationCreatedResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.getDelivery()).isEqualTo(InvitationDelivery.MANUAL);
        assertThat(body.getInvitationUrl())
                .startsWith("https://theblastbeast.test/admin/invitar/");

        ResponseEntity<List<AdminInvitation>> pending = rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                new ParameterizedTypeReference<>() {});
        assertThat(pending.getBody()).extracting("email").containsExactly(email);
        verify(mailSender).send(any(MimeMessage.class));
    }

    private ResponseEntity<InvitationCreatedResponse> invite(String token, String displayName,
            String email) {
        return rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "displayName", displayName,
                        "email", email), jsonHeaders(token)),
                InvitationCreatedResponse.class);
    }

    private String extractUrl(String text) {
        for (String line : text.split("\n")) {
            if (line.startsWith("https://") && line.contains("/admin/invitar/")) {
                return line.trim();
            }
        }
        throw new AssertionError("No se encontró el enlace de invitación en el correo");
    }
}
