# Diccionario de datos propuesto

Tipos PostgreSQL orientativos. `VARCHAR(n)` requiere que el equipo apruebe límites `n`; `TEXT` puede usarse para `reason` y `address` si no se define un límite. Importes: `NUMERIC(19,2)` sujeto a aprobación. Fechas modeladas como `TIMESTAMP WITHOUT TIME ZONE` para corresponder con `LocalDateTime`.

## Tablas del dominio actual

### `beer_product`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `VARCHAR(64)` | PK; identificador existente |
| `name` | `VARCHAR(200)` | NOT NULL, no vacío |
| `volume_ml` | `INTEGER` | NOT NULL, `> 0` |
| `units_per_basket` | `INTEGER` | NOT NULL, `> 0` y par |
| `container_type` | `VARCHAR(32)` | NOT NULL; `RETURNABLE_EXCLUSIVE`, `RETURNABLE_SHARED`, `NON_RETURNABLE_CAN` |
| `container_group` | `VARCHAR(100)` | NULL salvo envase compartido, donde se requiere valor no vacío |
| `image_filename` | `VARCHAR(68)` | NULL o SHA-256 hexadecimal con extensión `.png`/`.jpg`; referencia al almacén local, introducida por V114 |

### `product_price`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `product_id` | `VARCHAR(64)` | PK parcial, FK a `beer_product` |
| `presentation_code` | `VARCHAR(32)` | PK parcial; `UNIT`, `HALF_BASKET`, `FULL_BASKET` |
| `price` | `NUMERIC(19,2)` | NOT NULL, `> 0`; precio vigente de la presentación |

### `inventory_item`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `BIGINT GENERATED ALWAYS AS IDENTITY` | PK técnica |
| `product_id` | `VARCHAR(64)` | NOT NULL, FK y UNIQUE; un inventario por producto |
| `total_units` | `INTEGER` | NOT NULL, `>= 0`; única cantidad persistida |

### `stock_movement`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `BIGINT GENERATED ALWAYS AS IDENTITY` | PK técnica |
| `product_id` | `VARCHAR(64)` | NOT NULL, FK a `beer_product` |
| `movement_type` | `VARCHAR(16)` | NOT NULL; `ENTRY` o `EXIT` |
| `units` | `INTEGER` | NOT NULL, `> 0` |
| `reason` | `TEXT` | NOT NULL, no vacío |
| `occurred_at` | `TIMESTAMP(6) WITHOUT TIME ZONE` | NOT NULL |

No se incluye columna de actor o venta: no existen en `StockMovement` actual.

### `customer`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `VARCHAR(64)` | PK; identificador de negocio |
| `name` | `VARCHAR(200)` | NOT NULL, no vacío |
| `phone` | `VARCHAR(50)` | NOT NULL, no vacío |
| `address` | `TEXT` | NOT NULL, no vacío |
| `balance` | `NUMERIC(19,2)` | NOT NULL DEFAULT 0, `>= 0`; deuda agregada del cliente. Se mapea desde `Customer.getBalance()`; el atributo Java `saldo` no necesita cambiar. |

La deuda general se obtiene como `balance - SUM(saldos pendientes no negativos de ventas asociadas)`. Cada saldo de venta es `GREATEST(total histórico de líneas - pagos, 0)`, aplicado antes de sumar por cliente. Un sobrepago persistido es una inconsistencia que debe detectarse y corregirse, no un crédito automático contra otra venta. La asignación de deuda de ventas no se duplica en una columna/tabla.

### `seller`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `VARCHAR(32)` | PK; formato actual `SEL-...` o ID suministrado |
| `name` | `VARCHAR(200)` | NOT NULL |
| `phone` | `VARCHAR(50)` | NOT NULL |
| `address` | `TEXT` | NOT NULL |

### `sale`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `VARCHAR(48)` | PK; ID generado `SALE-<UUID>` |
| `created_at` | `TIMESTAMP WITHOUT TIME ZONE` | NOT NULL |
| `seller_id` | `VARCHAR(32)` | NOT NULL, FK a `seller` |
| `customer_id` | `VARCHAR(64)` | NULL, FK a `customer`; requerido por regla de servicio si hay saldo pendiente |
| `registered_by_user_id` | `BIGINT` | NULL, FK a `user_account`; V117, actor autenticado de la venta. Las ventas históricas permanecen NULL. No sustituye `seller_id`. |

### `sale_line`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `BIGINT GENERATED ALWAYS AS IDENTITY` | PK técnica |
| `sale_id` | `VARCHAR(48)` | NOT NULL, FK a `sale` |
| `product_id` | `VARCHAR(64)` | NOT NULL, FK a `beer_product` |
| `presentation_code` | `VARCHAR(32)` | NOT NULL; código estable de `SalePresentation` |
| `quantity` | `INTEGER` | NOT NULL, `> 0`; número de presentaciones |
| `units_per_basket_snapshot` | `INTEGER` | NOT NULL, `> 0` y par; capacidad usada al vender |
| `unit_price` | `NUMERIC(19,2)` | NOT NULL, `> 0`; precio histórico por presentación |

Subtotal derivado: `quantity * unit_price`. Unidades equivalentes derivadas con el código de presentación y capacidad snapshot.

### `sale_payment`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `BIGINT GENERATED ALWAYS AS IDENTITY` | PK técnica |
| `sale_id` | `VARCHAR(48)` | NOT NULL, FK a `sale` |
| `amount` | `NUMERIC(19,2)` | NOT NULL, `> 0` |
| `occurred_at` | `TIMESTAMP(6) WITHOUT TIME ZONE` | NOT NULL |

El pago inicial positivo y cada abono son filas separadas. La suma no debe exceder el total de la venta; validar en operación transaccional.

### `user_account`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `BIGINT GENERATED BY DEFAULT AS IDENTITY` | PK; permite IDs asignados si el repositorio los requiere |
| `username` | `VARCHAR(100)` | NOT NULL; unicidad funcional sobre `lower(trim(username))` |
| `password_hash` | `VARCHAR(255)` | NOT NULL; hash, nunca contraseña en claro |
| `role` | `VARCHAR(32)` | NOT NULL; `ADMINISTRATOR` o `WORKER` |
| `active` | `BOOLEAN` | NOT NULL DEFAULT TRUE |
| `seller_id` | `VARCHAR(32)` | NULL, FK a `seller` |
| `created_at` | `TIMESTAMP WITHOUT TIME ZONE` | NOT NULL |

La unicidad de `username` debe implementarse como unicidad funcional sobre `lower(trim(username))`, equivalente a la normalización de `InMemoryUserRepository`. La búsqueda debe aplicar la misma normalización. Un índice único funcional evita que ` Ana `, `ana` y `ANA` coexistan.

### Reconstrucción de `sale_line`

Al leer una venta, recuperar `unit_price` y `units_per_basket_snapshot` directamente de cada fila `sale_line`. Nunca reconstruir el precio usando `product_price`, pues representa el precio vigente y podría diferir del cobrado. `SaleLine` requiere una futura fábrica/constructor de rehidratación que acepte ambos valores históricos explícitamente; se conservará el constructor normal de venta para capturar valores actuales.

## Políticas de borrado e índices

Todas las claves foráneas se definen explícitamente con `ON DELETE RESTRICT`, sin cascadas. Así no se puede eliminar una venta con líneas o pagos, ni eliminar catálogo/personas que tengan referencias históricas. Las operaciones fallidas deben usar `ROLLBACK` de la transacción.

Índices sugeridos que no quedan cubiertos por PK/UNIQUE: `sale_line(sale_id)`, `sale_line(product_id)`, `sale_payment(sale_id)`, `sale(seller_id)`, `sale(customer_id, created_at)`, `sale(created_at)`, `stock_movement(product_id, occurred_at)` y `user_account(seller_id)`. El índice compuesto de `sale(customer_id, created_at)` cubre búsquedas por `customer_id`; no hace falta otro índice simple para esa columna. La PK compuesta de `product_price(product_id, presentation_code)` ya cubre búsquedas por `product_id`; no crear índice adicional. `inventory_item(product_id)` ya queda indexado por UNIQUE.

No repetir índices derivados de PK/UNIQUE ni crear un índice simple cuando el mismo prefijo está cubierto por uno compuesto.

## Proveedores, pedidos y obligaciones explícitas (esquema implementado)

V118 separa la mercancía comprada/recibida de la obligación financiera confirmada. Crear un pedido o registrar una recepción no inserta obligaciones ni egresos. Una persona administradora registra manualmente un concepto y el monto original confirmado por el negocio. El pedido asociado es opcional y, si se informa, debe pertenecer al mismo proveedor.

### `supplier_obligation`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `BIGINT GENERATED ALWAYS AS IDENTITY` | PK técnica |
| `supplier_id` | `BIGINT` | NOT NULL, FK a `supplier`, `ON DELETE RESTRICT` |
| `purchase_order_id` | `BIGINT` | NULL, FK a `purchase_order`, `ON DELETE RESTRICT` |
| `concept` | `VARCHAR(240)` | NOT NULL, no vacío; concepto o referencia del soporte |
| `original_amount` | `NUMERIC(19,2)` | NOT NULL, `> 0`; monto confirmado explícitamente |
| `paid_amount` | `NUMERIC(19,2)` | NOT NULL, inicia en cero y no supera el monto original |
| `created_by_user_id` | `BIGINT` | NOT NULL, FK a `user_account`; actor autenticado |
| `created_by_username` | `VARCHAR(80)` | NOT NULL; nombre histórico del actor |
| `created_at` | `TIMESTAMP(6) WITHOUT TIME ZONE` | NOT NULL |
| `idempotency_key` | `VARCHAR(64)` | NOT NULL, UNIQUE |
| `request_fingerprint` | `CHAR(64)` | NOT NULL, huella SHA-256 de la solicitud |

El saldo pendiente se deriva de `original_amount - paid_amount`; el estado pagado se deriva de saldo cero. No hay vencimiento, interés, impuestos, costo unitario ni obligación automática desde el pedido o la recepción.

### `supplier_obligation_payment`

| Columna | Tipo | Restricción / significado |
|---|---|---|
| `id` | `BIGINT GENERATED ALWAYS AS IDENTITY` | PK técnica |
| `obligation_id` | `BIGINT` | NOT NULL, FK a `supplier_obligation`, `ON DELETE RESTRICT` |
| `amount` | `NUMERIC(19,2)` | NOT NULL, `> 0`; no puede superar el saldo pendiente |
| `payment_method` | `VARCHAR(24)` | NOT NULL; método registrado en Caja |
| `paid_by_user_id` | `BIGINT` | NOT NULL, FK a `user_account`; actor autenticado |
| `paid_by_username` | `VARCHAR(80)` | NOT NULL; nombre histórico del actor |
| `paid_at` | `TIMESTAMP(6) WITHOUT TIME ZONE` | NOT NULL |
| `idempotency_key` | `VARCHAR(64)` | NOT NULL, UNIQUE |
| `request_fingerprint` | `CHAR(64)` | NOT NULL, huella SHA-256 de la solicitud |
| `cash_movement_id` | `BIGINT` | NOT NULL, UNIQUE, FK a `cash_movement`; egreso conciliado |

El abono, el egreso `SUPPLIER_OBLIGATION_PAYMENT` / `SUPPLIER_PAYMENT` y el incremento de `paid_amount` se confirman en una transacción PostgreSQL. La repetición de la misma clave y carga devuelve el pago original; usarla con otros datos se rechaza. Los permisos de trabajo permiten consulta/registro de obligaciones y pagos solo a administradores.

## Tablas previstas para módulos futuros

La lista siguiente se conserva como conceptos no implementados en el modelo propuesto original; no incluye Compras, Recepciones ni Obligaciones a Proveedores, que hoy existen en el esquema.

No se proponen todavía tablas para proveedor/compra, recepción, devolución, anulaciones, cuenta corriente/libro de cartera, auditoría, sucursal, lote/caducidad, método de pago o permisos dinámicos. No tienen correspondencia suficiente en las entidades y servicios analizados. Si la política de anulaciones requiere conservar historial, deberá diseñarse antes de habilitar borrado físico de ventas.

## Decisiones pendientes

- Confirmar precisión monetaria, longitudes y tratamiento de datos históricos.
- Confirmar snapshot de capacidad por línea y su constructor de rehidratación.
- Definir política de anulación futura; el borrado físico de ventas se restringe.
- Mantener `stock_movement` sin `sale_id` hasta aprobar evolución explícita del modelo Java.
