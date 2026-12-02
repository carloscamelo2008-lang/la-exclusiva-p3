BEGIN;

ALTER TABLE public.sale_line
    ADD COLUMN historical_product_name TEXT DEFAULT NULL;

COMMENT ON COLUMN public.sale_line.historical_product_name IS
    'Nombre del producto al registrar la venta; NULL si la línea se registró sin snapshot.';

COMMIT;
