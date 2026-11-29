package com.laexclusiva.time;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Centraliza la zona horaria usada para las fechas comerciales persistidas. */
public final class BusinessTime {
    /** Zona horaria comercial de La Exclusiva. */
    public static final ZoneId ZONE = ZoneId.of("America/Bogota");
    private static final Clock SYSTEM_CLOCK = Clock.system(ZONE);

    private BusinessTime() { }

    /**
     * Devuelve el reloj del sistema interpretado en la zona comercial.
     *
     * @return reloj del sistema en {@code America/Bogota}
     */
    public static Clock systemClock() {
        return SYSTEM_CLOCK;
    }

    /**
     * Obtiene la fecha y hora comercial a partir del instante indicado por el reloj.
     * La zona propia del reloj no modifica la interpretación comercial del instante.
     *
     * @param clock reloj que proporciona el instante
     * @return fecha y hora local de Bogotá
     * @throws IllegalArgumentException si el reloj es nulo
     */
    public static LocalDateTime now(Clock clock) {
        if (clock == null) throw new IllegalArgumentException("El reloj comercial es obligatorio.");
        return LocalDateTime.now(clock.withZone(ZONE));
    }

    /** @return fecha y hora actual de Bogotá */
    public static LocalDateTime now() {
        return now(SYSTEM_CLOCK);
    }
}
