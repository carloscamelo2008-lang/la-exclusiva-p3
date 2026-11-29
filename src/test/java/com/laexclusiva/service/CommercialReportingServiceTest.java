package com.laexclusiva.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import com.laexclusiva.model.UserAccount;
import com.laexclusiva.model.UserRole;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.repository.CommercialReportQuery;
import com.laexclusiva.repository.InMemoryUserRepository;
import com.laexclusiva.security.PasswordHasher;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Comprueba la autorización vigente y el alcance por vendedor de los reportes comerciales. */
class CommercialReportingServiceTest {
    private static final String PASSWORD = "Commercial-Reports-Unit-2026";
    private InMemoryUserRepository users;
    private AuthenticationService authentication;
    private CommercialReportingService service;
    private RecordingQuery query;

    @BeforeEach
    void setUp() {
        users = new InMemoryUserRepository();
        users.save(new UserAccount(null, "reports-worker", PasswordHasher.hash(PASSWORD), UserRole.WORKER, "SELLER-1"));
        users.save(new UserAccount(null, "reports-admin", PasswordHasher.hash(PASSWORD), UserRole.ADMINISTRATOR, null));
        authentication = new AuthenticationService(users);
        query = new RecordingQuery();
        service = new CommercialReportingService(query, new AuthorizationService(authentication.sessions()));
    }

    @Test
    void workerIsRestrictedToAssignedSellerAndCannotChooseAnotherSeller() {
        UserSession worker = authentication.createSession("reports-worker", PASSWORD).orElseThrow();
        CommercialReportPeriod period = new CommercialReportPeriod(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));

        service.salesBySellerAndProduct(worker, new CommercialSalesReportFilter(period, null, "P-1"));
        assertEquals("SELLER-1", query.salesFilter.sellerId());
        assertEquals("P-1", query.salesFilter.productId());
        assertEquals(1, query.salesCalls);

        assertThrows(SecurityException.class, () -> service.salesBySellerAndProduct(worker,
                new CommercialSalesReportFilter(period, "SELLER-2", null)));
        assertEquals(1, query.salesCalls, "Una solicitud fuera del vendedor asignado no debe llegar al puerto.");
    }

    @Test
    void workerCannotQueryCashReceiptsAndRevokedSessionCannotQuerySales() {
        UserSession worker = authentication.createSession("reports-worker", PASSWORD).orElseThrow();
        CommercialReportPeriod period = new CommercialReportPeriod(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 2));

        assertThrows(SecurityException.class, () -> service.salesReceiptsByEffectiveDate(worker, period));
        assertEquals(0, query.receiptCalls);

        authentication.revoke(worker);
        assertThrows(SecurityException.class, () -> service.salesBySellerAndProduct(worker,
                new CommercialSalesReportFilter(period, null, null)));
        assertEquals(0, query.salesCalls);
    }

    @Test
    void administratorCanFilterAnySellerAndReadReceiptsButRoleChangesTakeEffect() {
        UserSession administrator = authentication.createSession("reports-admin", PASSWORD).orElseThrow();
        CommercialReportPeriod period = new CommercialReportPeriod(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31));

        service.salesBySellerAndProduct(administrator,
                new CommercialSalesReportFilter(period, "SELLER-2", "P-2"));
        assertEquals("SELLER-2", query.salesFilter.sellerId());
        service.salesReceiptsByEffectiveDate(administrator, period);
        assertEquals(1, query.receiptCalls);

        UserAccount changed = users.findByUsername("reports-admin").orElseThrow();
        changed.setRole(UserRole.WORKER);
        changed.setSellerId("SELLER-2");
        users.update(changed);
        assertThrows(SecurityException.class, () -> service.salesReceiptsByEffectiveDate(administrator, period));
        assertEquals(1, query.receiptCalls, "El rol actualizado debe denegar la lectura de caja a la sesión anterior.");
    }

    private static final class RecordingQuery implements CommercialReportQuery {
        private int salesCalls;
        private int receiptCalls;
        private CommercialSalesReportFilter salesFilter;

        @Override public List<SalesBySellerProductReportRow> salesBySellerAndProduct(
                CommercialSalesReportFilter filter) {
            salesCalls++;
            salesFilter = filter;
            return List.of();
        }

        @Override public List<DailySalesReceiptsReportRow> salesReceiptsByEffectiveDate(CommercialReportPeriod period) {
            receiptCalls++;
            return List.of();
        }
    }
}
