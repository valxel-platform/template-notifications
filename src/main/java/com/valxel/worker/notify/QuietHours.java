package com.valxel.worker.notify;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

/** A person's quiet hours, in their own time zone; a window may cross midnight (22:00 to 07:00). */
final class QuietHours {

    private QuietHours() {}

    /** When the quiet window that {@code now} falls in ends, or empty if now isn't quiet. */
    static Optional<Instant> endsAt(Instant now, LocalTime start, LocalTime end, ZoneId zone) {
        if (start == null || end == null || start.equals(end)) {
            return Optional.empty();
        }
        ZonedDateTime local = now.atZone(zone);
        LocalTime t = local.toLocalTime();
        boolean quiet = start.isBefore(end) ? !t.isBefore(start) && t.isBefore(end) : !t.isBefore(start) || t.isBefore(end);
        if (!quiet) {
            return Optional.empty();
        }
        ZonedDateTime ends = local.with(end);
        return Optional.of((ends.isAfter(local) ? ends : ends.plusDays(1)).toInstant());
    }
}
