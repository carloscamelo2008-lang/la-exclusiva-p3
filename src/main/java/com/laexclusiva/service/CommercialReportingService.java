package com.laexclusiva.service;

import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.repository.CommercialReportQuery;
import java.util.List;

/**
 * Frontera autorizada de consulta comercial. Las ventas de trabajadores se restringen al vendedor
 * asociado a su identidad vigente; el recaudo requiere además permiso explícito de caja.
 */
public final class CommercialReportingService {
    private final CommercialReportQuery reports;
    private final AuthorizationService authorization;

    /**
     * Crea el servicio con el puerto de consulta y la autoridad de sesiones compartida.
     *
     * @param reports puerto de consultas de solo lectura
     * @param authorization autoridad de sesiones compartida con la aplicación
     * @throws IllegalArgumentException si falta una dependencia
     */
    public CommercialReportingService(CommercialReportQuery reports, AuthorizationService authorization) {
        if (reports == null || authorization == null) {
            throw new IllegalArgumentException("La consulta y la autoridad de autorización son obligatorias.");
        }
        this.reports = reports;
        this.authorization = authorization;
    }

    /**
     * Consulta ventas por período, vendedor y producto. Un usuario sin {@link Permission#VIEW_SELLERS}
     * solo puede consultar el vendedor asociado a su sesión actual.
     *
     * @param actor sesión vigente
     * @param filter filtros de fechas y, opcionalmente, vendedor y producto
     * @return filas de facturación por vendedor asociado y producto
     * @throws SecurityException si la sesión no es vigente o el vendedor solicitado está fuera de su alcance
     */
    public List<SalesBySellerProductReportRow> salesBySellerAndProduct(
            UserSession actor, CommercialSalesReportFilter filter) {
        if (filter == null) throw new IllegalArgumentException("El filtro de ventas es obligatorio.");
        return authorization.execute(actor, Permission.VIEW_SALES, () -> {
            AuthenticatedPrincipal principal = AuthorizationService.operationActor();
            if (principal == null) throw new SecurityException("No se validó la identidad de la sesión.");
            CommercialSalesReportFilter scoped = filter;
            if (!principal.role().hasPermission(Permission.VIEW_SELLERS)) {
                String assignedSeller = principal.sellerId();
                if (assignedSeller == null || assignedSeller.isBlank()) {
                    throw new SecurityException("La cuenta no tiene un vendedor asociado para consultar ventas.");
                }
                if (filter.sellerId() != null && !filter.sellerId().equals(assignedSeller)) {
                    throw new SecurityException("La sesión solo puede consultar su vendedor asociado.");
                }
                scoped = filter.forSeller(assignedSeller);
            }
            return reports.salesBySellerAndProduct(scoped);
        });
    }

    /**
     * Consulta recaudos efectivos de pagos iniciales y abonos a ventas por fecha de caja.
     * No incluye deuda general ni ingresos manuales.
     *
     * @param actor sesión vigente con permiso actual de consulta de caja
     * @param period período inclusivo interpretado en la zona de negocio
     * @return filas diarias de recaudos, sin ventas facturadas
     * @throws SecurityException si la sesión no cuenta con permiso vigente de consulta de caja
     */
    public List<DailySalesReceiptsReportRow> salesReceiptsByEffectiveDate(
            UserSession actor, CommercialReportPeriod period) {
        if (period == null) throw new IllegalArgumentException("El período de recaudos es obligatorio.");
        return authorization.execute(actor, Permission.VIEW_CASH,
                () -> reports.salesReceiptsByEffectiveDate(period));
    }
}
