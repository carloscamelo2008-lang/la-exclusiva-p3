package com.laexclusiva.model;

import java.math.BigDecimal;

/**
 * Total facturado de un producto dentro de las ventas de un vendedor asociado.
 * Los nombres son etiquetas del catálogo actual; los identificadores y el precio de venta
 * histórico son la referencia estable disponible en el esquema.
 *
 * @param sellerId identificador persistido del vendedor asociado a la venta
 * @param sellerName nombre actual del vendedor
 * @param productId identificador persistido del producto
 * @param productName nombre actual del producto
 * @param saleCount número de ventas distintas que contienen el producto
 * @param unitsSold unidades individuales equivalentes, usando la capacidad histórica de canasta
 * @param invoicedTotal suma de precio histórico por cantidad, sin restar recaudos
 */
public record SalesBySellerProductReportRow(String sellerId, String sellerName, String productId,
                                           String productName, long saleCount, long unitsSold,
                                           BigDecimal invoicedTotal) {
    public SalesBySellerProductReportRow {
        if (sellerId == null || sellerId.isBlank() || sellerName == null || sellerName.isBlank()
                || productId == null || productId.isBlank() || productName == null || productName.isBlank()
                || saleCount <= 0 || unitsSold <= 0 || invoicedTotal == null
                || invoicedTotal.signum() < 0) {
            throw new IllegalArgumentException("La fila de ventas requiere datos e importes válidos.");
        }
    }
}
