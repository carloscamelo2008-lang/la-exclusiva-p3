package com.laexclusiva.ui.controller;

import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.service.AuthenticatedPrincipal;
import com.laexclusiva.service.AuthorizationService;
import java.math.BigDecimal;
import java.util.Objects;

/** Intento de abono de una sola sesión; propiedad de su menú, nunca global ni persistido. */
final class PortfolioPaymentRecovery {
    record Intent(String saleId, String customerId, String customerDescription, BigDecimal amount,
                  PaymentMethod method, String key) {
        Intent {
            Objects.requireNonNull(saleId); Objects.requireNonNull(customerId);
            Objects.requireNonNull(customerDescription); Objects.requireNonNull(amount);
            Objects.requireNonNull(method); Objects.requireNonNull(key);
            if (saleId.isBlank() || key.isBlank() || amount.signum() <= 0) throw new IllegalArgumentException("Intento inválido.");
        }
    }
    private final UserSession owner;
    private final AuthenticatedPrincipal identity;
    private Intent intent;

    PortfolioPaymentRecovery(UserSession session, AuthorizationService authorization) {
        owner = Objects.requireNonNull(session);
        identity = authorization.currentPrincipal(session);
    }

    private void check(UserSession session, AuthorizationService authorization) {
        try {
            if (session != owner) throw new SecurityException("El intento pertenece a otra sesión.");
            AuthenticatedPrincipal current = authorization.currentPrincipal(session);
            if (!identity.equals(current) || !current.role().hasPermission(Permission.REGISTER_PAYMENT))
                throw new SecurityException("La sesión ya no autoriza recuperar el abono.");
        } catch (SecurityException denied) { intent = null; throw denied; }
    }

    synchronized Intent find(UserSession session, AuthorizationService authorization) {
        check(session, authorization); return intent;
    }
    synchronized void begin(UserSession session, AuthorizationService authorization, Intent requested) {
        check(session, authorization);
        if (intent != null && !intent.equals(requested)) throw new IllegalStateException("Debe recuperar primero el abono original.");
        intent = requested;
    }
    synchronized void complete(String key) {
        if (intent != null && intent.key().equals(key)) intent = null;
    }
    synchronized void clear() { intent = null; }
}
