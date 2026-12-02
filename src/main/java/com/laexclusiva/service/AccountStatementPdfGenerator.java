package com.laexclusiva.service;

import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SalePayment;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.awt.Color;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.time.LocalDate;
import java.time.ZoneId;
import com.laexclusiva.model.CustomerAccountStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** Presentación informativa del snapshot autorizado; no consulta ni modifica información financiera. */
public final class AccountStatementPdfGenerator {
    private static final float LEFT = 48;
    private static final float WIDTH = PDRectangle.A4.getWidth() - LEFT * 2;
    private static final float CONTENT_TOP = 674;
    private static final float BOTTOM = 102;
    private static final Color BLUE = new Color(12, 48, 101);
    private static final Color GOLD = new Color(193, 145, 39);
    private static final Color INK = new Color(34, 47, 65);
    private static final Color PALE = new Color(237, 243, 251);
    private static final String NOTICE = "Documento informativo. No equivale a factura electrónica.";
    private final PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private final PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private record Row(String text, boolean heading, boolean highlight) { }

    public byte[] generate(AccountStatementData data) {
        if (data == null) throw new IllegalArgumentException("Los datos del estado de cuenta son obligatorios.");
        return render(data.generatedDate(), "Cliente: " + data.customer().getName() + " (" + data.customer().getId() + ")", rows(data));
    }

    /**
     * Presenta una sola instantánea autorizada, sin releer ni conciliar datos financieros.
     * @param data estado consolidado vigente
     * @param information metadatos informativos autorizados del mismo cliente
     * @return documento informativo en PDF
     * @throws IllegalArgumentException si los clientes no coinciden
     */
    public byte[] generate(CustomerAccountStatement data, StatementInformation information) {
        if (data == null || information == null || !data.customerId().equals(information.customerId()))
            throw new IllegalArgumentException("La información debe corresponder al mismo cliente.");
        return render(data.generatedAt().atZone(ZoneId.of("America/Bogota")).toLocalDate(),
                "Cliente: " + data.customerName() + " (" + data.customerId() + ")", consolidatedRows(data, information));
    }

    private byte[] render(LocalDate generatedDate, String customer, List<Row> rows) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDImageXObject logo;
            try (var image = AccountStatementPdfGenerator.class.getResourceAsStream(
                    "/com/laexclusiva/ui/images/brand/logo-official.jpeg")) {
                if (image == null) throw new IOException("Recurso de identidad no disponible.");
                logo = JPEGFactory.createFromStream(document, image);
            }
            PDPageContentStream stream = null;
            float y = 0;
            String section = "";
            String saleReference = "";
            try {
                for (Row row : rows) {
                    if (row.heading()) saleReference = "";
                    if (row.highlight() && row.text().startsWith("Venta "))
                        saleReference = row.text().substring(0, row.text().indexOf(" | ") < 0 ? row.text().length() : row.text().indexOf(" | "));
                    PDType1Font font = row.heading() || row.highlight() ? bold : regular;
                    float size = row.heading() ? 11 : 10;
                    List<String> lines = wrap(pdfText(row.text()), font, size, WIDTH - 24);
                    // Reserve a following line for headings; long paragraphs can continue on the next page.
                    float needed = row.heading() ? 48 : row.highlight() && row.text().startsWith("Venta ") ? 60 : 22;
                    if (stream == null || y - needed < BOTTOM) {
                        if (stream != null) stream.close();
                        stream = newPage(document, generatedDate, customer, logo);
                        y = contentTop(customer);
                        if (!section.isEmpty() && !row.heading()) {
                            y = continuation(stream, section, saleReference, y);
                        }
                    }
                    if (row.heading()) section = row.text();
                    if (row.heading()) y -= 8;
                    for (String line : lines) {
                        if (y - 18 < BOTTOM) {
                            stream.close();
                            stream = newPage(document, generatedDate, customer, logo);
                            y = contentTop(customer);
                            y = continuation(stream, section, saleReference, y);
                        }
                        if (row.heading() || row.highlight()) {
                            stream.setNonStrokingColor(row.heading() ? BLUE : PALE);
                            stream.addRect(LEFT, y - 6, WIDTH, 21);
                            stream.fill();
                        }
                        text(stream, line, LEFT + 12, y, font, size, row.heading() ? Color.WHITE : INK);
                        y -= row.heading() ? 25 : 16;
                    }
                    y -= 6;
                }
            } finally {
                if (stream != null) stream.close();
            }
            int count = document.getNumberOfPages();
            for (int index = 0; index < count; index++) {
                try (var footer = new PDPageContentStream(document, document.getPage(index),
                        PDPageContentStream.AppendMode.APPEND, true, true)) {
                    footer.setStrokingColor(GOLD);
                    footer.moveTo(LEFT, 91);
                    footer.lineTo(LEFT + WIDTH, 91);
                    footer.stroke();
                    text(footer, NOTICE, LEFT, 74, regular, 8, INK);
                    text(footer, "Página " + (index + 1) + " de " + count, LEFT, 48, regular, 8, INK);
                }
            }
            document.save(output);
            return output.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("No se pudo generar el estado de cuenta PDF.");
        }
    }

    private PDPageContentStream newPage(PDDocument document, LocalDate generatedDate, String customer, PDImageXObject logo) throws IOException {
        PDPage page = new PDPage(PDRectangle.A4);
        document.addPage(page);
        var stream = new PDPageContentStream(document, page);
        stream.setNonStrokingColor(BLUE);
        stream.addRect(0, 738, PDRectangle.A4.getWidth(), 104);
        stream.fill();
        float logoScale = Math.min(82f / logo.getWidth(), 82f / logo.getHeight());
        float logoWidth = logo.getWidth() * logoScale;
        float logoHeight = logo.getHeight() * logoScale;
        stream.drawImage(logo, LEFT + WIDTH - logoWidth, 749 + (82 - logoHeight) / 2,
                logoWidth, logoHeight);
        text(stream, "LA EXCLUSIVA", LEFT, 802, bold, 19, Color.WHITE);
        text(stream, "Estado de cuenta", LEFT, 774, regular, 15, Color.WHITE);
        stream.setNonStrokingColor(GOLD);
        stream.addRect(LEFT, 750, 76, 3);
        stream.fill();
        text(stream, "Generado: " + generatedDate + " | " + generatedDate.format(
                DateTimeFormatter.ofPattern("d 'de' MMMM 'de' uuuu", Locale.forLanguageTag("es-CO"))),
                LEFT, 715, regular, 9, INK);
        text(stream, "Información de cartera | Valores en pesos colombianos (COP)", LEFT, 696, regular, 9, INK);
        float customerY = 674;
        for (String line : wrap(pdfText(customer), regular, 10, WIDTH)) {
            text(stream, line, LEFT, customerY, regular, 10, INK);
            customerY -= 14;
        }
        return stream;
    }

    private float continuation(PDPageContentStream stream, String section, String reference, float y) throws IOException {
        for (String line : wrap(pdfText(section + (reference.isEmpty() ? "" : " / " + reference)
                + " (continuación)"), bold, 10, WIDTH - 24)) {
            text(stream, line, LEFT + 12, y, bold, 10, BLUE);
            y -= 14;
        }
        return y - 8;
    }

    private float contentTop(String customer) throws IOException {
        return CONTENT_TOP - 24 - 14 * (wrap(pdfText(customer), regular, 10, WIDTH).size() - 1);
    }

    private static List<Row> rows(AccountStatementData data) {
        NumberFormat money = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));
        money.setMinimumFractionDigits(2);
        money.setMaximumFractionDigits(2);
        java.util.function.Function<BigDecimal, String> cop = value -> "COP $ " + money.format(value);
        List<Row> rows = new ArrayList<>();
        rows.add(new Row("RESUMEN FINANCIERO", true, false));
        rows.add(new Row("Deuda de ventas: " + cop.apply(data.totalBalance().subtract(data.generalDebt()).max(BigDecimal.ZERO)), false, true));
        rows.add(new Row("Deuda general (no asociada a ventas): " + cop.apply(data.generalDebt()), false, true));
        rows.add(new Row("Saldo total actualizado: " + cop.apply(data.totalBalance()), false, true));
        rows.add(new Row("La deuda general se presenta como saldo agregado, sin desglose de obligaciones individuales.", false, false));
        rows.add(new Row("VENTAS PENDIENTES", true, false));
        if (data.pendingSales().isEmpty()) rows.add(new Row("No hay ventas pendientes registradas en esta consulta.", false, false));
        for (Sale sale : data.pendingSales()) {
            rows.add(new Row("Venta " + sale.getId() + " | fecha " + sale.getCreatedAt().toLocalDate(), false, true));
            rows.add(new Row("Total: " + cop.apply(sale.calculateTotal()) + " | Pagado: " + cop.apply(sale.calculateTotalPaid())
                    + " | saldo: " + cop.apply(sale.calculateBalance()), false, false));
            for (var line : sale.getLines()) {
                String presentation = switch (line.getPresentation().code()) {
                    case "UNIT" -> "Unidad";
                    case "HALF_BASKET" -> "Media canasta";
                    case "FULL_BASKET" -> "Canasta completa";
                    default -> line.getPresentation().code();
                };
                rows.add(new Row(line.getProduct().getName() + " " + line.getProduct().getVolumeMl() + " ml | "
                        + presentation + " x " + line.getQuantity() + " | " + cop.apply(line.getSubtotal()), false, false));
            }
            List<SalePayment> payments = sale.getPayments();
            if (payments.isEmpty()) rows.add(new Row("Sin pagos registrados para esta venta.", false, false));
            for (int index = 0; index < payments.size(); index++) {
                SalePayment payment = payments.get(index);
                String kind = index == 0 && payment.getTimestamp().equals(sale.getCreatedAt()) ? "Pago inicial" : "Abono";
                rows.add(new Row(kind + " " + payment.getTimestamp().toLocalDate() + " "
                        + payment.getTimestamp().format(DateTimeFormatter.ofPattern("HH:mm")) + ": "
                        + cop.apply(payment.getAmount()) + " | Medio: " + method(payment.getPaymentMethod()), false, false));
            }
        }
        rows.add(new Row("COMPROMISO DE PAGO (INFORMATIVO)", true, false));
        rows.add(new Row("Compromiso de pago: " + (data.commitmentDate() == null ? "No registrado" : data.commitmentDate()), false, false));
        rows.add(new Row("El compromiso es informativo y no modifica los saldos del resumen financiero.", false, false));
        rows.add(new Row("LLAVE DEL NEGOCIO (INFORMATIVA)", true, false));
        // La ruta autorizada ya filtra esta información por configuración y verificación.
        // El renderer no lee variables de entorno ni consulta perfiles o datos financieros.
        rows.add(new Row(data.paymentKey() == null ? "Llave de pago: No disponible para este documento."
                : "Llave de pago configurada: " + data.paymentKey(), false, false));
        rows.add(new Row("Instrucciones: confirme con administración el medio y titular antes de pagar.", false, false));
        rows.add(new Row("Los pagos incluidos constan como registrados hasta la fecha de generación; verifique cualquier pago posterior en el sistema.", false, false));
        return rows;
    }

    private static List<Row> consolidatedRows(CustomerAccountStatement data, StatementInformation information) {
        NumberFormat money = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));
        money.setMinimumFractionDigits(2);
        money.setMaximumFractionDigits(2);
        java.util.function.Function<BigDecimal, String> cop = value -> "COP $ " + money.format(value);
        List<Row> result = new ArrayList<>();
        var totals = data.summary(); // Totales del contrato: no se suman de nuevo sus movimientos.
        result.add(new Row("RESUMEN FINANCIERO", true, false));
        result.add(new Row("Ventas fiadas: " + cop.apply(totals.creditSalesPendingTotal()), false, true));
        result.add(new Row("Deuda histórica: " + cop.apply(totals.historicalDebtPendingTotal()), false, true));
        result.add(new Row("Obligaciones individuales: " + cop.apply(totals.individualObligationsPendingTotal()), false, true));
        result.add(new Row("Total pendiente: " + cop.apply(totals.grandTotalPending()), false, true));
        result.add(new Row("VENTAS FIADAS Y ABONOS", true, false));
        if (data.creditSales().isEmpty()) result.add(new Row("Sin ventas fiadas registradas.", false, false));
        for (var sale : data.creditSales()) {
            result.add(new Row("Venta " + sale.saleId() + " | fecha " + sale.createdAt().toLocalDate(), false, true));
            result.add(new Row("Total: " + cop.apply(sale.totalAmount()) + " | Pagado: " + cop.apply(sale.paidAmount())
                    + " | Saldo: " + cop.apply(sale.pendingBalance()) + " | " + (sale.status() == CustomerAccountStatement.CreditSale.Status.PAID ? "Pagada" : "Pendiente"), false, false));
            for (var item : sale.items()) {
                String name = item.historicalProductName() == null ? "Nombre histórico no registrado" : item.historicalProductName();
                String presentation = switch (item.presentation()) {
                    case "UNIT" -> "Unidad"; case "HALF_BASKET" -> "Media canasta"; case "FULL_BASKET" -> "Canasta completa"; default -> item.presentation();
                };
                result.add(new Row(name + " [" + item.productId() + "] | " + presentation + " x " + item.quantity()
                        + " | Precio unitario: " + cop.apply(item.unitPrice()) + " | Subtotal: " + cop.apply(item.subtotal()), false, false));
            }
            for (var payment : sale.payments()) result.add(new Row("Pago " + payment.getTimestamp().format(DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"))
                    + " | " + cop.apply(payment.getAmount()) + " | Medio: " + method(payment.getPaymentMethod()), false, false));
        }
        result.add(new Row("DEUDA HISTÓRICA", true, false));
        result.add(new Row("Saldo histórico: " + cop.apply(data.historicalDebt().pendingBalance()), false, true));
        result.add(new Row("Los abonos históricos no se atribuyen a obligaciones individuales.", false, false));
        for (var movement : data.historicalDebt().movements()) result.add(new Row(
                (movement.type() == com.laexclusiva.model.GeneralDebtMovementType.PAYMENT ? "Abono" : "Cargo")
                + " " + movement.occurredAt().format(DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"))
                + " | " + movement.description() + " | " + cop.apply(movement.amount())
                + " | Medio: " + method(movement.paymentMethod()), false, false));
        result.add(new Row("OBLIGACIONES INDIVIDUALES", true, false));
        if (data.individualObligations().isEmpty()) result.add(new Row("Sin obligaciones individuales registradas.", false, false));
        for (var obligation : data.individualObligations()) {
            result.add(new Row("Obligación #" + obligation.obligationId() + " | " + obligation.concept(), false, true));
            result.add(new Row("Original: " + cop.apply(obligation.originalAmount()) + " | Pendiente: " + cop.apply(obligation.pendingAmount())
                    + " | " + (obligation.status() == com.laexclusiva.model.GeneralObligation.Status.PAID ? "Pagada" : "Pendiente"), false, false));
            for (var payment : obligation.payments()) result.add(new Row("Abono " + payment.occurredAt().format(DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"))
                    + " | " + cop.apply(payment.amount()) + " | Medio: " + method(payment.paymentMethod()), false, false));
        }
        result.add(new Row("COMPROMISO DE PAGO (INFORMATIVO)", true, false));
        result.add(new Row("Compromiso de pago: " + (information.commitmentDate() == null ? "No registrado" : information.commitmentDate()), false, false));
        result.add(new Row("Datos informativos consultados por separado; no modifican los saldos del documento.", false, false));
        result.add(new Row("LLAVE DEL NEGOCIO (INFORMATIVA)", true, false));
        result.add(new Row(information.paymentKey() == null ? "Llave de pago: No disponible para este documento."
                : "Llave de pago configurada: " + information.paymentKey(), false, false));
        return result;
    }

    private static String method(PaymentMethod method) {
        if (method == null) return "No registrado";
        return switch (method) {
            case EFECTIVO -> "Efectivo";
            case TRANSFERENCIA -> "Transferencia";
            case TARJETA -> "Tarjeta";
            case OTRO -> "Otro";
        };
    }

    private static void text(PDPageContentStream stream, String value, float x, float y,
                             PDType1Font font, float size, Color color) throws IOException {
        stream.beginText();
        stream.setFont(font, size);
        stream.setNonStrokingColor(color);
        stream.newLineAtOffset(x, y);
        stream.showText(pdfText(value));
        stream.endText();
    }

    private static String pdfText(String value) {
        String safe = value.replace('\u2014', '-').replace('\u2013', '-').replace('\u2019', '\'');
        return safe.replaceAll("[^\\x20-\\x7E\\xA0-\\xFF]", "?");
    }

    private static List<String> wrap(String value, PDType1Font font, float size, float width) throws IOException {
        List<String> result = new ArrayList<>();
        String remaining = value.strip();
        while (!remaining.isEmpty()) {
            int cut = 0;
            int space = 0;
            float used = 0;
            while (cut < remaining.length()) {
                float next = font.getStringWidth(remaining.substring(cut, cut + 1)) * size / 1000;
                if (used + next > width) break;
                used += next;
                if (remaining.charAt(cut) == ' ') space = cut;
                cut++;
            }
            if (cut == remaining.length()) { result.add(remaining); break; }
            int split = space > 0 ? space : Math.max(1, cut);
            result.add(remaining.substring(0, split).stripTrailing());
            remaining = remaining.substring(split).stripLeading();
        }
        return result.isEmpty() ? List.of("") : result;
    }
}
