package com.valxel.worker.notify;

import com.valxel.worker.events.Event;
import com.valxel.worker.events.EventHandler;
import com.valxel.worker.events.InvalidEventException;
import com.valxel.worker.events.Position;
import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * valxel.notification.preferences.saved.v1: {recipient, email, email_opt_in, quiet_start, quiet_end,
 * zone}. The latest for each person wins; an older position never overwrites a newer one. Opting out
 * keeps the row, so nothing is sent until they opt back in.
 */
@Component
public class PreferencesSavedHandler implements EventHandler {

    public static final String TYPE = "valxel.notification.preferences.saved.v1";
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    private final JdbcClient jdbc;

    public PreferencesSavedHandler(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void apply(Event event, Position at) {
        JsonNode data = event.data();
        boolean optIn = data.path("email_opt_in").asBoolean(false);
        String email = data.path("email").isString() ? data.path("email").asString().strip() : "";
        if (optIn && !EMAIL.matcher(email).matches()) {
            throw new InvalidEventException(TYPE + " needs data.email to be an address when opted in");
        }
        String zone = data.path("zone").isString() ? data.path("zone").asString() : "UTC";
        try {
            ZoneId.of(zone);
        } catch (DateTimeException e) {
            throw new InvalidEventException(TYPE + " needs data.zone to be an IANA time zone");
        }
        jdbc.sql("""
                        insert into notification_preferences
                            (recipient, email, email_opt_in, quiet_start, quiet_end, zone, source_partition, source_offset)
                        values (:recipient, :email, :optIn, :quietStart, :quietEnd, :zone, :partition, :offset)
                        on conflict (recipient) do update set
                            email = excluded.email,
                            email_opt_in = excluded.email_opt_in,
                            quiet_start = excluded.quiet_start,
                            quiet_end = excluded.quiet_end,
                            zone = excluded.zone,
                            source_partition = excluded.source_partition,
                            source_offset = excluded.source_offset,
                            updated_at = now()
                        where notification_preferences.source_offset < excluded.source_offset""")
                .param("recipient", event.dataText("recipient"))
                .param("email", email.isBlank() ? null : email)
                .param("optIn", optIn)
                .param("quietStart", time(data, "quiet_start"))
                .param("quietEnd", time(data, "quiet_end"))
                .param("zone", zone)
                .param("partition", at.partition())
                .param("offset", at.offset())
                .update();
    }

    private static LocalTime time(JsonNode data, String field) {
        JsonNode v = data.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        try {
            return LocalTime.parse(v.asString());
        } catch (RuntimeException e) {
            throw new InvalidEventException(TYPE + " needs data." + field + " as HH:MM");
        }
    }
}
