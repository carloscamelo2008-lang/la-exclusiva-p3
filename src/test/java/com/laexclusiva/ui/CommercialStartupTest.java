package com.laexclusiva.ui;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.laexclusiva.persistence.jdbc.DatabaseConfig;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CommercialStartupTest {
    @Test
    void acceptsOnlyExplicitLocalCommercialUrls() {
        assertTrue(DatabaseConfig.fromCommercialEnvironment(config("localhost:5432/negocio"))
                .getUrl().startsWith("jdbc:postgresql://localhost:5432/negocio?"));
        assertTrue(DatabaseConfig.fromCommercialEnvironment(config("127.0.0.1/negocio"))
                .getUrl().startsWith("jdbc:postgresql://127.0.0.1/negocio?"));
        for (String invalid : new String[]{"localhost,127.0.0.1/negocio", "db.example/negocio",
                "localhost/la_exclusiva_test", "localhost/LA_EXCLUSIVA_TEST", "localhost/la%5fexclusiva_test",
                "localhost/negocio?PGHOST=remote", "localhost:65536/negocio", "localhost:0/negocio", "localhost/"}) {
            assertThrows(IllegalArgumentException.class, () -> DatabaseConfig.fromCommercialEnvironment(config(invalid)));
        }
    }

    @Test
    void keepsInternalPostgresConfigurationIndependentOfPointOfSalePolicy() {
        assertTrue(DatabaseConfig.fromEnvironment(config("db.example/negocio"))
                .getUrl().equals("jdbc:postgresql://db.example/negocio"));
    }

    @Test
    void rejectsMemoryAndMissingPostgresConfigurationWithoutFallingBack() {
        assertThrows(IllegalArgumentException.class, () ->
                ApplicationServices.commercialFromEnvironment(Map.of(ApplicationServices.MODE_ENV, "memory")));
        assertThrows(IllegalArgumentException.class, () -> ApplicationServices.commercialFromEnvironment(Map.of()));
        assertThrows(IllegalArgumentException.class, () ->
                ApplicationServices.commercialFromEnvironment(config("localhost/la_exclusiva_test")));
    }

    private static Map<String, String> config(String target) {
        return Map.of(DatabaseConfig.URL_ENV, "jdbc:postgresql://" + target,
                DatabaseConfig.USER_ENV, "fixture", DatabaseConfig.PASSWORD_ENV, "fixture");
    }
}
