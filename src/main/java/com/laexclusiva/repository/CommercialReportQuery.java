package com.laexclusiva.repository;

import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import java.util.List;

/** Puerto de consultas comerciales de solo lectura; no modifica ventas ni movimientos de caja. */
public interface CommercialReportQuery {
    /**
     * Agrupa facturación por vendedor y producto, aplicando filtros de negocio ya autorizados.
     *
     * @param filter período y filtros opcionales de vendedor/producto
     * @return filas ordenadas por vendedor y producto; vacía cuando no hay ventas
     */
    List<SalesBySellerProductReportRow> salesBySellerAndProduct(CommercialSalesReportFilter filter);

    /**
     * Agrupa únicamente pagos recibidos por ventas, según la fecha efectiva del movimiento.
     *
     * @param period período inclusivo de consulta
     * @return filas ordenadas por fecha; vacía cuando no hay recaudos
     */
    List<DailySalesReceiptsReportRow> salesReceiptsByEffectiveDate(CommercialReportPeriod period);
}
