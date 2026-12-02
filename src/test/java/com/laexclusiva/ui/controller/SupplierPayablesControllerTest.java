package com.laexclusiva.ui.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class SupplierPayablesControllerTest {
    @Test
    void parsesColombianAndInternationalMoneyInputAndRejectsAmbiguousDecimals() {
        assertEquals(new BigDecimal("1234.50"), SupplierPayablesController.parseMoney("1.234,50", "importe"));
        assertEquals(new BigDecimal("100.00"), SupplierPayablesController.parseMoney("100,00", "importe"));
        assertEquals(new BigDecimal("1234.50"), SupplierPayablesController.parseMoney("1,234.50", "importe"));
        assertEquals(new BigDecimal("100.50"), SupplierPayablesController.parseMoney("100.50", "importe"));
        assertEquals(new BigDecimal("1234"), SupplierPayablesController.parseMoney("1.234", "importe"));
        assertThrows(IllegalArgumentException.class,
                () -> SupplierPayablesController.parseMoney("1.234,567", "importe"));
        assertThrows(IllegalArgumentException.class,
                () -> SupplierPayablesController.parseMoney("cien", "importe"));
    }
}
