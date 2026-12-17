package com.valxel.worker.notify;

import com.valxel.worker.audit.Actor;
import com.valxel.worker.audit.AuditUnavailableException;
import com.valxel.worker.audit.Auditor;
import com.valxel.worker.events.InvalidEventException;
import com.valxel.worker.flags.Flags;
import com.valxel.worker.outcomes.ProductEvents;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Sends the queued notifications that are due, a batch at a time; several replicas share the queue
 * (skip locked). For each: the product's email flag for that person, then their preferences (no
 * address or opted out: skipped), then their quiet hours (deferred to when they end), then SES. A
 * failed send is retried with backoff, then marked failed and reported.
 *
 * <p>Each sent, skipped or failed notification is an audit record (ids only), and every outcome is a
 * product event. The send is audited before SES is called, so an email never leaves unrecorded; if
 * the audit trail is down, that notification stays pending for the next poll.
 *
 * <p>shortcut: a crash between SES accepting and the row's commit sends that email again on restart;
 * add SES's idempotency (a message tag checked against the configuration set's events) if that matters.
 */
@Component
public class Sender {

    private static final Logger log = LoggerFactory.getLogger(Sender.class);

    record Due(String id, String recipient, String template, String values, String product, int attempts,
            String email, boolean optIn, LocalTime quietStart, LocalTime quietEnd, String zone) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Templates templates;
    private final EmailSender email;
    private final Flags flags;
    private final ObjectMapper mapper;
    private final int batch;
    private final int maxAttempts;
    private final Duration retention;
    private final Auditor auditor;
    private final Actor self;

    public Sender(JdbcClient jdbc, PlatformTransactionManager transactions, Templates templates, EmailSender email,
            Flags flags, ObjectMapper mapper, Auditor auditor,
            @Value("${spring.application.name}") String service,
            @Value("${app.notify.batch:20}") int batch,
            @Value("${app.notify.max-attempts:5}") int maxAttempts,
            @Value("${app.notify.retention:P30D}") Duration retention) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.templates = templates;
        this.email = email;
        this.flags = flags;
        this.mapper = mapper;
        this.batch = batch;
        this.maxAttempts = maxAttempts;
        this.retention = retention;
        this.auditor = auditor;
        this.self = Actor.service(service);
    }

    /** The product's flag for email notifications: on in dev and staging, off in production until released. */
    public static String emailFlag(String product) {
        return product + ".notifications.email";
    }

    @Scheduled(initialDelayString = "${app.notify.poll:PT5S}", fixedDelayString = "${app.notify.poll:PT5S}")
    public void tick() {
        while (sendDue(Instant.now()) == batch) {
            // a full batch: there may be more due now
        }
    }

    /** Handles one batch of what's due at {@code now}; returns how many it took. */
    public int sendDue(Instant now) {
        Integer taken = tx.execute(status -> {
            List<Due> due = jdbc.sql("""
                            select n.id, n.recipient, n.template, n."values"::text as v, n.product, n.attempts,
                                   p.email, coalesce(p.email_opt_in, false) as opt_in, p.quiet_start, p.quiet_end,
                                   coalesce(p.zone, 'UTC') as zone
                            from notifications n left join notification_preferences p on p.recipient = n.recipient
                            where n.status = 'pending' and (n.send_after is null or n.send_after <= :now)
                            order by n.created_at
                            limit :batch
                            for update of n skip locked""")
                    .param("now", Timestamp.from(now))
                    .param("batch", batch)
                    .query((rs, i) -> new Due(rs.getString("id"), rs.getString("recipient"), rs.getString("template"),
                            rs.getString("v"), rs.getString("product"), rs.getInt("attempts"), rs.getString("email"),
                            rs.getBoolean("opt_in"), rs.getObject("quiet_start", LocalTime.class),
                            rs.getObject("quiet_end", LocalTime.class), rs.getString("zone")))
                    .list();
            for (Due n : due) {
                try {
                    handle(n, now);
                } catch (AuditUnavailableException e) {
                    // Untouched and pending: the next poll tries again. Rolling back would resend the batch's sent ones.
                    log.warn("notification {} held: the audit trail is unavailable", n.id());
                }
            }
            return due.size();
        });
        return taken == null ? 0 : taken;
    }

    private void handle(Due n, Instant now) {
        if (!flags.enabled(emailFlag(n.product()), n.recipient())) {
            skip(n, "flag_off", now);
            return;
        }
        if (n.email() == null || !n.optIn()) {
            skip(n, n.email() == null ? "no_contact" : "opted_out", now);
            return;
        }
        var quiet = QuietHours.endsAt(now, n.quietStart(), n.quietEnd(), ZoneId.of(n.zone()));
        if (quiet.isPresent()) {
            jdbc.sql("update notifications set send_after = :at where id = :id")
                    .param("at", Timestamp.from(quiet.get())).param("id", n.id()).update();
            ProductEvents.record("notification_deferred", Map.of("template", n.template()));
            return;
        }
        Templates.Message message;
        try {
            message = templates.render(n.template(), NotificationRequestedHandler.values(mapper.readTree(n.values())));
        } catch (InvalidEventException e) {
            // The template changed since the request was checked: sending can't succeed.
            log.error("notification {} can't render: {}", n.id(), e.getMessage());
            fail(n, "template", now);
            return;
        }
        audit(n, "notification.send", "success", "", Map.of());
        try {
            String messageId = email.send(n.email(), message);
            finish(n.id(), "sent", null, messageId, now);
            ProductEvents.record("notification_sent", Map.of("template", n.template()));
        } catch (RuntimeException e) {
            int attempts = n.attempts() + 1;
            if (attempts >= maxAttempts) {
                log.error("notification {} failed after {} attempts", n.id(), attempts, e);
                fail(n, "send", now);
            } else {
                log.warn("notification {} send attempt {} failed: {}", n.id(), attempts, e.getClass().getSimpleName());
                jdbc.sql("update notifications set attempts = :a, send_after = :at where id = :id")
                        .param("a", attempts)
                        .param("at", Timestamp.from(now.plusSeconds(30L << Math.min(attempts, 10))))
                        .param("id", n.id())
                        .update();
            }
        }
    }

    private void skip(Due n, String reason, Instant now) {
        audit(n, "notification.skip", "denied", reason, Map.of());
        finish(n.id(), "skipped", reason, null, now);
        ProductEvents.record("notification_skipped", Map.of("template", n.template(), "reason", reason));
    }

    private void fail(Due n, String reason, Instant now) {
        audit(n, "notification.send", "failure", reason, Map.of("attempts", n.attempts() + 1));
        finish(n.id(), "failed", reason, null, now);
        ProductEvents.record("notification_failed", Map.of("template", n.template(), "reason", reason));
    }

    /** Who was (or wasn't) sent what: the notification and the person, by id; never the address or text. */
    private void audit(Due n, String action, String outcome, String reason, Map<String, ?> details) {
        Map<String, Object> d = new LinkedHashMap<>(details);
        d.put("template", n.template());
        auditor.record(action, self, "notification", List.of(n.id()), outcome, reason, n.recipient(), d);
    }

    private void finish(String id, String status, String reason, String messageId, Instant now) {
        jdbc.sql("""
                        update notifications set status = :status, reason = :reason, message_id = :messageId,
                            finished_at = :now where id = :id""")
                .param("status", status).param("reason", reason).param("messageId", messageId)
                .param("now", Timestamp.from(now)).param("id", id)
                .update();
    }

    /** Forgets finished notifications (and the values they carried) after app.notify.retention. */
    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT1H")
    public int prune() {
        return jdbc.sql("delete from notifications where status <> 'pending' and finished_at < :cutoff")
                .param("cutoff", Timestamp.from(Instant.now().minus(retention)))
                .update();
    }
}
