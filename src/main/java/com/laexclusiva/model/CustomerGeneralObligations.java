package com.laexclusiva.model;

import java.math.BigDecimal;
import java.util.List;

/** Vista de Cartera para un cliente, con los movimientos históricos separados por origen. */
public record CustomerGeneralObligations(Historical historical, List<Individual> individual) {
    public CustomerGeneralObligations {
        individual = List.copyOf(individual);
    }

    public record Historical(BigDecimal pendingAmount, List<GeneralDebtMovement> movements) {
        public Historical {
            movements = List.copyOf(movements);
        }
    }

    public record Individual(GeneralObligation obligation, List<GeneralDebtMovement> payments) {
        public Individual {
            payments = List.copyOf(payments);
        }
    }
}
