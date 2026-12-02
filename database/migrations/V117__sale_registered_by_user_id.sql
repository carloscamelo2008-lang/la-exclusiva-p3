BEGIN;

ALTER TABLE public.sale
    ADD COLUMN registered_by_user_id BIGINT NULL REFERENCES public.user_account(id) ON DELETE RESTRICT;

COMMIT;
