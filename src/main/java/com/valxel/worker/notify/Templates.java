package com.valxel.worker.notify;

import com.valxel.worker.events.InvalidEventException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * The messages this component sends, one file each under {@code resources/notifications/<key>.txt}:
 * a {@code Subject: ...} line, a blank line, then the plain-text body. {@code {{name}}} is replaced by
 * the request's value of that name. Email isn't a private channel: no PHI in a template or its values.
 */
@Component
public class Templates {

    private static final Pattern KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final Pattern FIELD = Pattern.compile("\\{\\{([a-z_]+)}}");

    public record Message(String subject, String body) {}

    /** Renders the template, or an InvalidEventException naming what's wrong (never a value). */
    public Message render(String key, Map<String, String> values) {
        String text = load(key);
        int split = text.indexOf("\n\n");
        if (!text.startsWith("Subject: ") || split < 0) {
            throw new IllegalStateException("notifications/" + key + ".txt needs a Subject: line and a blank line");
        }
        // One line, so a value can't add a header.
        String subject = fill(key, text.substring("Subject: ".length(), split), values).replaceAll("[\\r\\n]+", " ");
        return new Message(subject.strip(), fill(key, text.substring(split + 2), values));
    }

    private static String load(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new InvalidEventException("template must be a lowercase key");
        }
        try (InputStream in = Templates.class.getResourceAsStream("/notifications/" + key + ".txt")) {
            if (in == null) {
                throw new InvalidEventException("no template " + key);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new IllegalStateException("can't read template " + key, e);
        }
    }

    private static String fill(String key, String text, Map<String, String> values) {
        Matcher m = FIELD.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String v = values.get(m.group(1));
            if (v == null) {
                throw new InvalidEventException("template " + key + " needs values." + m.group(1));
            }
            m.appendReplacement(out, Matcher.quoteReplacement(v));
        }
        return m.appendTail(out).toString();
    }
}
