package com.laexclusiva.service;

import java.time.LocalDate;

/** Metadatos informativos filtrados: no contienen saldos, notas administrativas ni credenciales. */
public record StatementInformation(String customerId, LocalDate commitmentDate, String paymentKey) { }
