package com.valxel.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.valxel.worker.audit.Actor;
import com.valxel.worker.audit.AuditUnavailableException;
import com.valxel.worker.audit.Auditor;
import com.valxel.worker.events.Event;
import com.valxel.worker.events.InvalidEventException;
import com.valxel.worker.events.Position;
import com.valxel.worker.flags.Flags;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/** Requests, preferences and sending against real Postgres (Testcontainers; needs Docker). */
@SpringBootTest(properties = "app.notify.poll=PT1H")
@Testcontainers
class NotificationsIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.0");

    // 2026-12-18 12:00 in Chicago: not quiet for the default preferences below.
    static final Instant NOON = Instant.parse("2026-12-18T18:00:00Z");

    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired NotificationRequestedHandler requested;
    @Autowired PreferencesSavedHandler preferences;
    @Autowired Sender sender;
    @MockitoBean EmailSender email;
    @MockitoBean Flags flags;
    @MockitoBean Auditor auditor;

    static final Actor SELF = Actor.service("template-notifications");

    private long offset;

    @BeforeEach
    void clean() {
        jdbc.sql("truncate notifications, notification_preferences, applied_events").update();
        when(flags.enabled(anyString(), anyString())).thenReturn(true);
        when(email.send(anyString(), any())).thenReturn("m-1");
    }

    private Event event(String type, String data) {
        return Event.parse("""
                {"specversion":"1.0","id":"e-%d","source":"emr/intake-api","type":"%s","data":%s}"""
                .formatted(++offset, type, data), mapper);
    }

    private void prefs(String recipient, String data) {
        preferences.apply(event(PreferencesSavedHandler.TYPE, "{\"recipient\":\"%s\",%s}".formatted(recipient, data)),
                new Position("t", 0, ++offset));
    }

    private void request(String id, String recipient) {
        requested.apply(event(NotificationRequestedHandler.TYPE, """
                {"id":"%s","recipient":"%s","template":"welcome","values":{"name":"Ada"}}"""
                .formatted(id, recipient)), new Position("t", 0, ++offset));
    }

    private Map<String, Object> row(String id) {
        return jdbc.sql("select status, reason, message_id, send_after, attempts from notifications where id = :id")
                .param("id", id).query().singleRow();
    }

    @Test
    void anOptedInPersonGetsTheEmail() {
        prefs("p-1", "\"email\":\"ada@example.com\",\"email_opt_in\":true,\"zone\":\"America/Chicago\"");
        request("n-1", "p-1");
        request("n-1", "p-1"); // a duplicate request queues it once
        assertThat(sender.sendDue(NOON)).isEqualTo(1);
        assertThat(row("n-1")).containsEntry("status", "sent").containsEntry("message_id", "m-1");
        verify(email).send(eq("ada@example.com"), eq(new Templates.Message("Welcome, Ada",
                "Hello Ada,\n\nYour account is ready. You can change which messages you get, and when, in your settings.\n")));
        verify(flags).enabled("emr.notifications.email", "p-1");
        verify(auditor).record("notification.send", SELF, "notification", List.of("n-1"), "success", "", "p-1",
                Map.of("template", "welcome"));
        assertThat(sender.sendDue(NOON)).isZero();
    }

    @Test
    void optedOutNoContactAndFlagOffAreSkipped() {
        prefs("p-1", "\"email\":\"ada@example.com\",\"email_opt_in\":false");
        when(flags.enabled("emr.notifications.email", "p-3")).thenReturn(false);
        prefs("p-3", "\"email\":\"cy@example.com\",\"email_opt_in\":true");
        request("n-1", "p-1");
        request("n-2", "p-2");
        request("n-3", "p-3");
        sender.sendDue(NOON);
        assertThat(row("n-1")).containsEntry("status", "skipped").containsEntry("reason", "opted_out");
        assertThat(row("n-2")).containsEntry("status", "skipped").containsEntry("reason", "no_contact");
        assertThat(row("n-3")).containsEntry("status", "skipped").containsEntry("reason", "flag_off");
        verify(email, never()).send(anyString(), any());
        verify(auditor).record("notification.skip", SELF, "notification", List.of("n-1"), "denied", "opted_out", "p-1",
                Map.of("template", "welcome"));
        verify(auditor).record("notification.skip", SELF, "notification", List.of("n-2"), "denied", "no_contact", "p-2",
                Map.of("template", "welcome"));
    }

    @Test
    void quietHoursDeferUntilTheyEnd() {
        prefs("p-1", """
                "email":"ada@example.com","email_opt_in":true,"quiet_start":"22:00","quiet_end":"07:00",
                "zone":"America/Chicago\"""");
        request("n-1", "p-1");
        Instant lateEvening = Instant.parse("2026-12-18T05:30:00Z");
        sender.sendDue(lateEvening);
        assertThat(row("n-1")).containsEntry("status", "pending");
        assertThat(sender.sendDue(Instant.parse("2026-12-18T12:59:00Z"))).isZero();
        sender.sendDue(Instant.parse("2026-12-18T13:00:00Z"));
        assertThat(row("n-1")).containsEntry("status", "sent");
    }

    @Test
    void aFailedSendIsRetriedThenMarkedFailed() {
        prefs("p-1", "\"email\":\"ada@example.com\",\"email_opt_in\":true");
        request("n-1", "p-1");
        when(email.send(anyString(), any())).thenThrow(new IllegalStateException("throttled"));
        Instant now = NOON;
        for (int i = 1; i < 5; i++) {
            sender.sendDue(now);
            assertThat(row("n-1")).containsEntry("status", "pending").containsEntry("attempts", i);
            now = now.plusSeconds(86_400);
        }
        sender.sendDue(now);
        assertThat(row("n-1")).containsEntry("status", "failed").containsEntry("reason", "send");
        verify(auditor).record("notification.send", SELF, "notification", List.of("n-1"), "failure", "send", "p-1",
                Map.of("attempts", 5, "template", "welcome"));
    }

    @Test
    void anAuditTrailThatsDownSendsNothing() {
        prefs("p-1", "\"email\":\"ada@example.com\",\"email_opt_in\":true");
        request("n-1", "p-1");
        when(auditor.record(anyString(), any(), anyString(), any(), anyString(), anyString(), anyString(), any()))
                .thenThrow(new AuditUnavailableException("down", null));
        sender.sendDue(NOON);
        verify(email, never()).send(anyString(), any());
        assertThat(row("n-1")).containsEntry("status", "pending");
    }

    @Test
    void aTemplateThatNoLongerRendersFails() {
        prefs("p-1", "\"email\":\"ada@example.com\",\"email_opt_in\":true");
        request("n-1", "p-1");
        jdbc.sql("update notifications set \"values\" = '{}'::jsonb where id = 'n-1'").update();
        sender.sendDue(NOON);
        assertThat(row("n-1")).containsEntry("status", "failed").containsEntry("reason", "template");
    }

    @Test
    void anOlderPreferenceNeverOverwritesANewerOne() {
        prefs("p-1", "\"email\":\"new@example.com\",\"email_opt_in\":true");
        preferences.apply(event(PreferencesSavedHandler.TYPE,
                "{\"recipient\":\"p-1\",\"email\":\"old@example.com\",\"email_opt_in\":true}"), new Position("t", 0, 0));
        assertThat(jdbc.sql("select email from notification_preferences").query(String.class).single())
                .isEqualTo("new@example.com");
    }

    @Test
    void brokenRequestsAndPreferencesAreRefused() {
        assertThatThrownBy(() -> requested.apply(event(NotificationRequestedHandler.TYPE,
                "{\"id\":\"n-1\",\"recipient\":\"p-1\",\"template\":\"welcome\",\"values\":{\"name\":1}}"),
                new Position("t", 0, 1))).isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> requested.apply(event(NotificationRequestedHandler.TYPE,
                "{\"id\":\"n-1\",\"recipient\":\"p-1\",\"template\":\"welcome\",\"values\":[]}"),
                new Position("t", 0, 1))).isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> requested.apply(event(NotificationRequestedHandler.TYPE,
                "{\"id\":\"n-1\",\"recipient\":\"p-1\",\"template\":\"welcome\"}"),
                new Position("t", 0, 1))).hasMessage("template welcome needs values.name");
        assertThatThrownBy(() -> prefs("p-1", "\"email\":\"not an address\",\"email_opt_in\":true"))
                .isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> prefs("p-1", "\"email_opt_in\":false,\"zone\":\"Mars/Base\""))
                .hasMessageContaining("data.zone");
        assertThatThrownBy(() -> prefs("p-1", "\"email_opt_in\":false,\"quiet_start\":\"late\""))
                .hasMessageContaining("data.quiet_start");
        prefs("p-1", "\"email_opt_in\":false,\"quiet_start\":null");
    }

    @Test
    void finishedNotificationsAreForgotten() {
        prefs("p-1", "\"email\":\"ada@example.com\",\"email_opt_in\":true");
        request("n-1", "p-1");
        request("n-2", "p-1");
        sender.sendDue(NOON);
        jdbc.sql("update notifications set finished_at = now() - interval '31 days' where id = 'n-1'").update();
        assertThat(sender.prune()).isEqualTo(1);
        sender.tick();
    }
}
