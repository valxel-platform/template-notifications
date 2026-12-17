package com.valxel.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class QuietHoursTest {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
    private static final LocalTime TEN_PM = LocalTime.of(22, 0);
    private static final LocalTime SEVEN_AM = LocalTime.of(7, 0);

    @Test
    void aWindowAcrossMidnightEndsTheNextMorning() {
        // 23:30 in Chicago (05:30 UTC the next day, CST).
        assertThat(QuietHours.endsAt(Instant.parse("2026-12-18T05:30:00Z"), TEN_PM, SEVEN_AM, CHICAGO))
                .contains(Instant.parse("2026-12-18T13:00:00Z"));
        // 03:00 in Chicago: the same morning.
        assertThat(QuietHours.endsAt(Instant.parse("2026-12-18T09:00:00Z"), TEN_PM, SEVEN_AM, CHICAGO))
                .contains(Instant.parse("2026-12-18T13:00:00Z"));
    }

    @Test
    void outsideTheWindowIsntQuiet() {
        assertThat(QuietHours.endsAt(Instant.parse("2026-12-18T18:00:00Z"), TEN_PM, SEVEN_AM, CHICAGO)).isEmpty();
        assertThat(QuietHours.endsAt(Instant.parse("2026-12-18T13:00:00Z"), TEN_PM, SEVEN_AM, CHICAGO)).isEmpty();
    }

    @Test
    void aDaytimeWindow() {
        LocalTime noon = LocalTime.NOON;
        LocalTime two = LocalTime.of(14, 0);
        assertThat(QuietHours.endsAt(Instant.parse("2026-12-18T12:30:00Z"), noon, two, ZoneId.of("UTC")))
                .contains(Instant.parse("2026-12-18T14:00:00Z"));
        assertThat(QuietHours.endsAt(Instant.parse("2026-12-18T15:00:00Z"), noon, two, ZoneId.of("UTC"))).isEmpty();
    }

    @Test
    void noWindowOrAnEmptyOne() {
        Instant now = Instant.parse("2026-12-18T05:30:00Z");
        assertThat(QuietHours.endsAt(now, null, SEVEN_AM, CHICAGO)).isEmpty();
        assertThat(QuietHours.endsAt(now, TEN_PM, null, CHICAGO)).isEmpty();
        assertThat(QuietHours.endsAt(now, TEN_PM, TEN_PM, CHICAGO)).isEmpty();
    }
}
