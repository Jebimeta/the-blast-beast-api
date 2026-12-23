package com.theblastbeast.support;

import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;

/** Utilidades para inspeccionar los mensajes MIME generados en los tests. */
public final class MailTestUtils {

    private MailTestUtils() {
    }

    public static String body(MimeMessage message, String mimeType) throws Exception {
        List<String> bodies = new ArrayList<>();
        collect(message.getContent(), mimeType, bodies);
        if (bodies.isEmpty()) {
            throw new AssertionError("El mensaje no contiene una parte " + mimeType);
        }
        return bodies.get(0);
    }

    public static boolean hasMultipart(MimeMessage message, String subtype) throws Exception {
        return containsMultipart(message.getContent(), subtype);
    }

    private static void collect(Object content, String mimeType, List<String> bodies)
            throws Exception {
        if (content instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart part = multipart.getBodyPart(i);
                if (part.isMimeType("multipart/*")) {
                    collect(part.getContent(), mimeType, bodies);
                } else if (part.isMimeType(mimeType)) {
                    bodies.add(String.valueOf(part.getContent()));
                }
            }
        } else if (content instanceof String text) {
            bodies.add(text);
        }
    }

    private static boolean containsMultipart(Object content, String subtype) throws Exception {
        if (!(content instanceof Multipart multipart)) {
            return false;
        }
        String contentType = multipart.getContentType();
        if (contentType != null
                && contentType.toLowerCase().startsWith("multipart/" + subtype)) {
            return true;
        }
        for (int i = 0; i < multipart.getCount(); i++) {
            BodyPart part = multipart.getBodyPart(i);
            if (part.isMimeType("multipart/*")
                    && containsMultipart(part.getContent(), subtype)) {
                return true;
            }
        }
        return false;
    }
}
