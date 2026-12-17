# Working on this repo

Built from the Valxel template for notifications (Java 21, Spring Kafka, Postgres, Amazon SES). README.md
explains the design; this file is what to know before changing it.

## Commands

```bash
./gradlew test        # unit and integration tests; needs Docker for Postgres and Kafka
./gradlew check
```

Run them before you call a change done.

## Where a change goes

| To change | Edit |
| --- | --- |
| What a message says | `src/main/resources/notifications/<key>.txt` (a `Subject:` line, a blank line, the body) |
| Who gets what, and when | `notify/Sender.java` (flag, preferences, quiet hours, retries) |
| What requests and preferences carry | `notify/NotificationRequestedHandler.java`, `notify/PreferencesSavedHandler.java`, `contracts/` |
| How email leaves | `notify/EmailConfig.java`, `notify/SesEmailSender.java` |
| The store | a migration in `src/main/resources/db/migration/` |
| What the image is checked against | `conformance.yaml` |

## Conventions

- No PHI in a template or its values: email isn't a private channel. Link to the product instead.
- No email address, name or message content in logs, spans, events, audit records or error reports: ids only.
- Every sent, skipped or failed notification is audited (`Auditor`), and counted as a product event.
- Applying an event is idempotent, and an older preference never overwrites a newer one.
- An event that breaks its contract goes to the dead-letter topic, never half-applied.
- New behaviour goes behind its flag (`Flags.enabled`); sending email is behind `<product>.notifications.email`.

## Don't edit

- `src/test/java/com/valxel/worker/probe/` and `src/test/resources/db/migration/V900__probes.sql`: the
  test-only handler the platform's own tests drive.
- Platform packages (`audit`, `json`, `events`, `flags`, `outcomes`, `observability`) and `contracts/audit/`: change them in the template,
  not per product.
- `.github/workflows/security.yml` and `.github/scripts/`: managed by the platform.
