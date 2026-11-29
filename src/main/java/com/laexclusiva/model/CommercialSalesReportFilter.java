package com.laexclusiva.model;

/**
 * Filtro de lectura para las ventas agrupadas por vendedor asociado y producto.
 *
 * @param period período de ventas inclusivo
 * @param sellerId filtro de vendedor opcional; la capa de servicio limita a trabajadores a su asignación
 * @param productId filtro de producto opcional
 */
public record CommercialSalesReportFilter(CommercialReportPeriod period, String sellerId, String productId) {
    public CommercialSalesReportFilter {
        if (period == null) throw new IllegalArgumentException("El período del reporte es obligatorio.");
        sellerId = normalize(sellerId, "El vendedor");
        productId = normalize(productId, "El producto");
    }

    /**
     * Crea una copia con el vendedor autorizado, conservando el período y el producto seleccionados.
     *
     * @param authorizedSellerId vendedor derivado de la identidad validada
     * @return filtro restringido al vendedor indicado
     * @throws IllegalArgumentException si el vendedor no se especificó
     */
    public CommercialSalesReportFilter forSeller(String authorizedSellerId) {
        if (authorizedSellerId == null || authorizedSellerId.isBlank()) {
            throw new IllegalArgumentException("El vendedor autorizado es obligatorio.");
        }
        return new CommercialSalesReportFilter(period, authorizedSellerId, productId);
    }

    private static String normalize(String value, String label) {
        if (value == null) return null;
        String normalized = value.trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException(label + " no puede estar vacío.");
        return normalized;
    }
}
