package com.valxel.worker.notify;

import com.valxel.worker.events.Event;
import com.valxel.worker.events.EventHandler;
import com.valxel.worker.events.InvalidEventException;
import com.valxel.worker.events.Position;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * valxel.notification.requested.v1: {id, recipient, template, values}. Checks the template renders
 * with these values (else the event is dead-lettered), then queues it; {@link Sender} decides when
 * and whether it goes, so a preference saved after the request still counts.
 */
@Component
public class NotificationRequestedHandler implements EventHandler {

    public static final String TYPE = "valxel.notification.requested.v1";

    private final JdbcClient jdbc;
    private final Templates templates;
    private final ObjectMapper mapper;

    public NotificationRequestedHandler(JdbcClient jdbc, Templates templates, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.templates = templates;
        this.mapper = mapper;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void apply(Event event, Position at) {
        String template = event.dataText("template");
        Map<String, String> values = values(event.data().path("values"));
        templates.render(template, values);
        String product = event.source() == null ? "" : event.source().split("/", 2)[0];
        jdbc.sql("""
                        insert into notifications (id, recipient, template, "values", product)
                        values (:id, :recipient, :template, cast(:values as jsonb), :product)
                        on conflict (id) do nothing""")
                .param("id", event.dataText("id"))
                .param("recipient", event.dataText("recipient"))
                .param("template", template)
                .param("values", mapper.writeValueAsString(values))
                .param("product", product.isBlank() ? "example" : product)
                .update();
    }

    /** A flat object of strings; anything else is a broken contract. */
    static Map<String, String> values(JsonNode node) {
        Map<String, String> out = new LinkedHashMap<>();
        if (node.isMissingNode() || node.isNull()) {
            return out;
        }
        if (!node.isObject()) {
            throw new InvalidEventException(TYPE + " needs data.values to be an object");
        }
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            if (!e.getValue().isString()) {
                throw new InvalidEventException(TYPE + " needs data.values." + e.getKey() + " to be a string");
            }
            out.put(e.getKey(), e.getValue().asString());
        }
        return out;
    }
}
