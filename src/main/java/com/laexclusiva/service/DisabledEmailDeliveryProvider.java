package com.laexclusiva.service;

/** El arranque comercial desactiva el transporte y la simulación. */
public final class DisabledEmailDeliveryProvider implements EmailDeliveryProvider {
    @Override public boolean isEnabled() { return false; }
    @Override public boolean isRealDelivery() { return false; }
    @Override public Result deliver(Message message) {
        throw new IllegalStateException("La entrega de correo está deshabilitada.");
    }
}
