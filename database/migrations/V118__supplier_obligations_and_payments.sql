-- Obligaciones y pagos explícitos a proveedores; la recepción de mercancía no crea deuda.
BEGIN;

CREATE TABLE supplier_obligation (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    supplier_id BIGINT NOT NULL REFERENCES supplier(id) ON DELETE RESTRICT,
    purchase_order_id BIGINT NULL REFERENCES purchase_order(id) ON DELETE RESTRICT,
    concept VARCHAR(240) NOT NULL,
    original_amount NUMERIC(19,2) NOT NULL,
    paid_amount NUMERIC(19,2) NOT NULL DEFAULT 0,
    created_by_user_id BIGINT NOT NULL REFERENCES user_account(id) ON DELETE RESTRICT,
    created_by_username VARCHAR(80) NOT NULL,
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    idempotency_key VARCHAR(64) NOT NULL UNIQUE,
    request_fingerprint CHAR(64) NOT NULL,
    CONSTRAINT ck_supplier_obligation_concept CHECK (btrim(concept) <> ''),
    CONSTRAINT ck_supplier_obligation_amount CHECK (original_amount > 0),
    CONSTRAINT ck_supplier_obligation_paid CHECK (paid_amount >= 0 AND paid_amount <= original_amount),
    CONSTRAINT ck_supplier_obligation_fingerprint CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_supplier_obligation_username CHECK (btrim(created_by_username) <> '')
);

CREATE TABLE supplier_obligation_payment (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    obligation_id BIGINT NOT NULL REFERENCES supplier_obligation(id) ON DELETE RESTRICT,
    amount NUMERIC(19,2) NOT NULL,
    payment_method VARCHAR(24) NOT NULL,
    paid_by_user_id BIGINT NOT NULL REFERENCES user_account(id) ON DELETE RESTRICT,
    paid_by_username VARCHAR(80) NOT NULL,
    paid_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    idempotency_key VARCHAR(64) NOT NULL UNIQUE,
    request_fingerprint CHAR(64) NOT NULL,
    cash_movement_id BIGINT NOT NULL UNIQUE REFERENCES cash_movement(id) ON DELETE RESTRICT,
    CONSTRAINT ck_supplier_obligation_payment_amount CHECK (amount > 0),
    CONSTRAINT ck_supplier_obligation_payment_method CHECK
        (payment_method IN ('EFECTIVO', 'TRANSFERENCIA', 'TARJETA', 'OTRO')),
    CONSTRAINT ck_supplier_obligation_payment_fingerprint CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_supplier_obligation_payment_username CHECK (btrim(paid_by_username) <> '')
);

CREATE INDEX ix_supplier_obligation_supplier ON supplier_obligation (supplier_id, created_at DESC, id DESC);
CREATE INDEX ix_supplier_obligation_order ON supplier_obligation (purchase_order_id) WHERE purchase_order_id IS NOT NULL;
CREATE INDEX ix_supplier_obligation_payment_order ON supplier_obligation_payment (obligation_id, paid_at, id);

ALTER TABLE cash_movement DROP CONSTRAINT ck_cash_movement_classification;
ALTER TABLE cash_movement ADD CONSTRAINT ck_cash_movement_classification CHECK (
    (source_type = 'SALE_INITIAL' AND direction = 'INCOME' AND category = 'SALE_INITIAL_PAYMENT')
    OR (source_type = 'SALE_INSTALLMENT' AND direction = 'INCOME' AND category = 'SALE_INSTALLMENT')
    OR (source_type = 'GENERAL_DEBT_PAYMENT' AND direction = 'INCOME' AND category = 'GENERAL_DEBT_PAYMENT')
    OR (source_type = 'MANUAL' AND direction = 'INCOME' AND category = 'OTHER_INCOME')
    OR (source_type = 'MANUAL' AND direction = 'EXPENSE'
        AND category IN ('SERVICES', 'ICE', 'WORKER_PAYMENT', 'WITHDRAWAL', 'OTHER_EXPENSE'))
    OR (source_type = 'SUPPLIER_OBLIGATION_PAYMENT' AND direction = 'EXPENSE' AND category = 'SUPPLIER_PAYMENT')
);

COMMIT;
