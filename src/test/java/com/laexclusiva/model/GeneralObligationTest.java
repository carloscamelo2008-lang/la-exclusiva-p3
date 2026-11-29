package com.laexclusiva.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class GeneralObligationTest {
    @Test
    void closesOnlyAtZeroAndRejectsExcessOrFurtherPayments() {
        var open = obligation("20.00", "20.00", GeneralObligation.Status.OPEN);
        var partial = open.applyPayment(new BigDecimal("8.00"));
        assertEquals(GeneralObligation.Status.OPEN, partial.status());
        assertEquals(new BigDecimal("12.00"), partial.pendingAmount());
        assertThrows(IllegalArgumentException.class, () -> partial.applyPayment(new BigDecimal("12.01")));
        var paid = partial.applyPayment(new BigDecimal("12.00"));
        assertEquals(new BigDecimal("0.00"), paid.pendingAmount());
        assertEquals(GeneralObligation.Status.PAID, paid.status());
        assertThrows(IllegalArgumentException.class, () -> paid.applyPayment(BigDecimal.ONE));
    }

    @Test
    void requiresPositiveOriginalAmountAndConsistentStatus() {
        assertThrows(IllegalArgumentException.class, () -> obligation("0", "0", GeneralObligation.Status.PAID));
        assertThrows(IllegalArgumentException.class, () -> obligation("20", "0", GeneralObligation.Status.OPEN));
        assertThrows(IllegalArgumentException.class, () -> obligation("20", "21", GeneralObligation.Status.OPEN));
    }

    private static GeneralObligation obligation(String original, String pending, GeneralObligation.Status status) {
        return new GeneralObligation(1, "customer", "Envases", new BigDecimal(original), new BigDecimal(pending),
                status, LocalDateTime.of(2026, 1, 1, 12, 0), 1, "created");
    }
}
