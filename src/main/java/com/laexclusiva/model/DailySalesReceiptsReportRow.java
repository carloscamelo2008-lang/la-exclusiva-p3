package com.laexclusiva.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Recaudo de ventas agrupado por la fecha efectiva registrada en el libro de caja.
 *
 * @param effectiveDate día contable del recaudo en la zona de negocio
 * @param receiptCount cantidad de pagos iniciales y abonos incluidos
 * @param amount importe efectivamente recibido por ventas
 * @throws IllegalArgumentException si la fila no representa un recaudo válido
 */
public record DailySalesReceiptsReportRow(LocalDate effectiveDate, long receiptCount, BigDecimal amount) {
    public DailySalesReceiptsReportRow {
        if (effectiveDate == null || receiptCount <= 0 || amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("La fila de recaudos requiere una fecha e importes positivos.");
        }
    }
}
