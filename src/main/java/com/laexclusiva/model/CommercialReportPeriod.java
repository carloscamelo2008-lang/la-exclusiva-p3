package com.laexclusiva.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Período comercial con extremos de fecha incluidos e interpretación horaria de Bogotá.
 * Las columnas históricas usan {@code TIMESTAMP WITHOUT TIME ZONE}; por eso los límites se
 * expresan como hora local de negocio y no se convierten en instantes UTC.
 *
 * @param fromInclusive primer día del reporte
 * @param throughInclusive último día del reporte
 * @throws IllegalArgumentException si falta una fecha, el orden es inválido o no puede calcularse
 *                                  el límite exclusivo siguiente
 */
public record CommercialReportPeriod(LocalDate fromInclusive, LocalDate throughInclusive) {
    /** Zona de negocio usada para interpretar los días sobre columnas PostgreSQL sin zona horaria. */
    public static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Bogota");

    public CommercialReportPeriod {
        if (fromInclusive == null || throughInclusive == null) {
            throw new IllegalArgumentException("Las fechas inicial y final son obligatorias.");
        }
        if (throughInclusive.isBefore(fromInclusive)) {
            throw new IllegalArgumentException("La fecha final no puede ser anterior a la inicial.");
        }
        if (throughInclusive.equals(LocalDate.MAX)) {
            throw new IllegalArgumentException("La fecha final no admite un día posterior.");
        }
    }

    /** @return inicio inclusivo del primer día como hora local de Bogotá */
    public LocalDateTime startInclusive() {
        return fromInclusive.atStartOfDay(BUSINESS_ZONE).toLocalDateTime();
    }

    /** @return inicio exclusivo del día posterior al último día como hora local de Bogotá */
    public LocalDateTime endExclusive() {
        return throughInclusive.plusDays(1).atStartOfDay(BUSINESS_ZONE).toLocalDateTime();
    }
}
