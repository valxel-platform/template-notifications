# template-notifications

The Valxel template for a component that emails people: Java 21, Spring Kafka, Postgres, Amazon SES.

Other components publish two CloudEvents to its topic:

| Event | Data | What happens |
| --- | --- | --- |
| `valxel.notification.preferences.saved.v1` | `recipient`, `email`, `email_opt_in`, `quiet_start`, `quiet_end` (HH:MM), `zone` (IANA) | The person's latest choices replace the old ones. |
| `valxel.notification.requested.v1` | `id`, `recipient`, `template`, `values` (strings) | Checked against the template, then queued. A broken request goes to the dead-letter topic. |

The sender (`notify/Sender.java`) takes what's due every few seconds. For each notification it checks,
in order:

1. **The product's flag** `<product>.notifications.email` for that person. It is off in production until
   released.
2. **Their preferences.** With no address, or opted out, the notification is skipped.
3. **Their quiet hours,** in their own time zone. A notification in quiet hours waits until they end.
4. **SES.** A failed send is retried with backoff, then marked failed and reported.

Every outcome is a row in `notifications` (`status`, `reason`); finished rows are deleted after 30 days.
The lasting record is the audit trail: `notification.send` (success, then failure if SES gives up) and
`notification.skip` (denied, with the reason), each naming the notification and the person by id
only. The send is audited before SES is called, so no email leaves unrecorded; if the audit trail is
down, the notification waits. The product events `notification_sent`, `_skipped` (by reason),
`_deferred` and `_failed` count each outcome by template.

**Templates** are plain-text files in `src/main/resources/notifications/<key>.txt`: a `Subject:` line,
a blank line, then the body, with `{{name}}` filled from the request's values. Email isn't a private
channel, so a template and its values never carry PHI. Link to the product instead.

**Delivery.** Delivery is at least once: if the process dies between SES accepting a message and the
row being marked sent, that message is sent again. The SES configuration set (`NOTIFY_CONFIGURATION_SET`)
records bounces and complaints.

Everything else (idempotent apply, dead letters, flags, product events, tracing, error reports)
works as in the event-worker template.
