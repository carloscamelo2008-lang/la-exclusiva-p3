package com.laexclusiva.ui.controller;

import com.laexclusiva.model.CollectionChannel;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.service.AuthenticatedPrincipal;
import com.laexclusiva.service.AuthorizationService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Avisos exclusivamente de interfaz, propiedad de un menú/sesión. Nunca ejecuta servicios,
 * reintenta escrituras ni acredita confirmaciones a partir de consultas o coincidencias.
 * La revocación se observa al validar el contexto; logout lo destruye inmediatamente.
 */
final class FollowupRecoveryContext {
    enum Operation { SAVE_PROFILE, PREPARE_WEEKLY }
    enum Status { IN_PROGRESS, UNCERTAIN }
    record ProfileIntent(CollectionChannel channel, boolean consent, boolean reminders,
                         LocalDate commitment, String note) { }
    record Notice(String localReference, Long actorUserId, UUID accountInstanceId,
                  String customerId, Operation operation, LocalDateTime startedAt,
                  ProfileIntent profile, Status status) {
        Notice uncertain() {
            return new Notice(localReference, actorUserId, accountInstanceId, customerId,
                    operation, startedAt, profile, Status.UNCERTAIN);
        }
    }
    private final UserSession owner;
    private final AuthorizationService authority;
    private final AuthenticatedPrincipal identity;
    private final Map<String, Notice> notices = new LinkedHashMap<>();
    private boolean closed;

    FollowupRecoveryContext(UserSession owner, AuthorizationService authority) {
        Objects.requireNonNull(authority).requireSessionAuthority();
        this.identity = authority.currentPrincipal(owner);
        this.owner = owner;
        this.authority = authority;
    }

    synchronized boolean belongsTo(UserSession session, AuthorizationService authorization) {
        return owner == session && authority == authorization;
    }

    /** Fallo transitorio de consulta: bloquear acceso sin borrar avisos; revocación: cerrar. */
    synchronized boolean validate() {
        if (closed) return false;
        try {
            var current = authority.currentPrincipal(owner);
            if (!identity.equals(current) || !current.role().hasPermission(Permission.MANAGE_COLLECTION)) {
                close();
                return false;
            }
            return true;
        } catch (SecurityException invalid) {
            close();
            return false;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    synchronized List<Notice> notices() {
        return validate() ? List.copyOf(notices.values()) : List.of();
    }

    synchronized boolean blocksWrites() {
        return !validate() || !notices.isEmpty();
    }

    synchronized Notice begin(String customerId, Operation operation, ProfileIntent profile) {
        if (!validate()) throw new SecurityException("La sesión de seguimiento no está vigente.");
        if (operation == Operation.SAVE_PROFILE && (customerId == null || customerId.isBlank() || profile == null)) {
            throw new IllegalArgumentException("El aviso requiere el cliente y los datos originales.");
        }
        // Operaciones ya iniciadas para destinos distintos pueden producir avisos diferentes.
        // Nunca sobrescribir ni expulsar silenciosamente avisos para liberar memoria.
        if (notices.size() >= 100 || notices.values().stream().anyMatch(n -> n.status() == Status.UNCERTAIN
                || n.operation() == operation && Objects.equals(n.customerId(), customerId))) {
            throw new IllegalStateException("Revise los avisos pendientes antes de iniciar otra gestión.");
        }
        String reference = "LOCAL-SEGUIMIENTO-" + UUID.randomUUID();
        Notice notice = new Notice(reference, identity.userId(), identity.accountInstanceId(), customerId,
                operation, LocalDateTime.now(ZoneId.of("America/Bogota")), profile, Status.IN_PROGRESS);
        notices.put(reference, notice);
        return notice;
    }

    synchronized void confirmed(Notice attempt) {
        if (attempt != null && notices.get(attempt.localReference()) == attempt) notices.remove(attempt.localReference());
    }

    synchronized void uncertain(Notice attempt) {
        if (validate() && attempt != null && notices.get(attempt.localReference()) == attempt) {
            notices.put(attempt.localReference(), attempt.uncertain());
        }
    }

    /** Reconocimiento manual, NO confirmación de la transacción ni permiso de reintento. */
    synchronized boolean acknowledge(String reference) {
        if (!validate()) return false;
        Notice notice = notices.get(reference);
        if (notice == null || notice.status() != Status.UNCERTAIN) return false;
        notices.remove(reference);
        return true;
    }

    synchronized void close() {
        notices.clear();
        closed = true;
    }
}
