package com.laexclusiva.repository;

import com.laexclusiva.model.GeneralObligation;
import java.util.List;
import java.util.Optional;

public interface GeneralObligationRepository {
    /** Devuelve vacío si otra creación reservó la misma clave. */
    Optional<GeneralObligation> insert(GeneralObligation obligation);
    Optional<GeneralObligation> find(long id);
    Optional<GeneralObligation> lock(long id);
    void updatePending(GeneralObligation obligation);
    List<GeneralObligation> findByCustomer(String customerId);
}
