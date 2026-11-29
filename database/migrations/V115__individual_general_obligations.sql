BEGIN;

CREATE TABLE public.customer_general_obligation (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id VARCHAR(64) NOT NULL REFERENCES public.customer (id) ON DELETE RESTRICT,
    concept VARCHAR(2000) NOT NULL CHECK (btrim(concept) <> ''),
    original_amount NUMERIC(19,2) NOT NULL CHECK (original_amount > 0 AND original_amount <> 'NaN'::numeric),
    pending_amount NUMERIC(19,2) NOT NULL CHECK (pending_amount >= 0 AND pending_amount <= original_amount),
    status VARCHAR(8) NOT NULL CHECK (
        (status = 'OPEN' AND pending_amount > 0) OR (status = 'PAID' AND pending_amount = 0)
    ),
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    created_by_user_id BIGINT NOT NULL REFERENCES public.user_account (id) ON DELETE RESTRICT,
    idempotency_key VARCHAR(64) NOT NULL UNIQUE CHECK (btrim(idempotency_key) <> ''),
    UNIQUE (id, customer_id)
);

CREATE INDEX idx_general_obligation_customer ON public.customer_general_obligation (customer_id, id);

ALTER TABLE public.customer_general_debt_movement
    ADD COLUMN obligation_id BIGINT,
    ADD CONSTRAINT fk_general_debt_movement_obligation
        FOREIGN KEY (obligation_id, customer_id)
        REFERENCES public.customer_general_obligation (id, customer_id) ON DELETE RESTRICT;

CREATE INDEX idx_general_debt_movement_obligation
    ON public.customer_general_debt_movement (obligation_id, occurred_at, id)
    WHERE obligation_id IS NOT NULL;

COMMIT;
