package com.laexclusiva.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class CommercialReportPeriodTest {
    @Test
    void createsInclusiveBogotaWallClockBoundariesForTimestampColumns() {
        CommercialReportPeriod period = new CommercialReportPeriod(
                LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 30));

        assertEquals(LocalDateTime.of(2026, 11, 29, 0, 0), period.startInclusive());
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), period.endExclusive());
        assertEquals("America/Bogota", CommercialReportPeriod.BUSINESS_ZONE.getId());
    }

    @Test
    void rejectsInvalidOrUnboundedDateRanges() {
        assertThrows(IllegalArgumentException.class,
                () -> new CommercialReportPeriod(null, LocalDate.of(2026, 1, 1)));
        assertThrows(IllegalArgumentException.class,
                () -> new CommercialReportPeriod(LocalDate.of(2026, 1, 2), LocalDate.of(2026, 1, 1)));
        assertThrows(IllegalArgumentException.class,
                () -> new CommercialReportPeriod(LocalDate.of(2026, 1, 1), LocalDate.MAX));
    }
}
