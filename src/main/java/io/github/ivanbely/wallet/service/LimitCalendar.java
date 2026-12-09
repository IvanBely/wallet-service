package io.github.ivanbely.wallet.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** Which calendar day a debit counts against for the daily limit; the day boundary is in {@code wallet.limits.zone}. */
@Component
public class LimitCalendar {

    private final Clock clock;
    private final ZoneId zone;

    public LimitCalendar(Clock clock, @Value("${wallet.limits.zone:UTC}") ZoneId zone) {
        this.clock = clock;
        this.zone = zone;
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(zone));
    }

    public LocalDate dayOf(OffsetDateTime moment) {
        return moment.atZoneSameInstant(zone).toLocalDate();
    }
}
