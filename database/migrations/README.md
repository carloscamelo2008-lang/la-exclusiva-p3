# Despliegue de V110–V118

## Instalación desde cero

`database/deployment/install.psql` requiere un esquema `public` vacío y el rol
dueño/instalador con permisos de DDL. Ejecuta el comando documentado en
[PostgreSQL y JDBC](../README.md#instalación-comercial-y-rol-aplicativo).
El orden es `V001 → V004 → V002 → V100 … V112 → V113 → V114 → V115 → V116 → V117 → V118`. El instalador
registra las 22 versiones en `public.schema_migration` tras aplicar todas
las migraciones. `ON_ERROR_STOP` detiene la ejecución ante errores; las
migraciones tienen transacciones individuales, por lo que un fallo puede dejar
cambios previos confirmados y sin historial final. Conserva el diagnóstico y
no repitas el instalador sobre una base parcialmente instalada. Para operar,
configura el rol aplicativo separado descrito en la guía JDBC.

Para comprobar el instalador con JUnit, prepara una base aislada
`la_exclusiva_test` con este mismo script, configura `LAEXCLUSIVA_TEST_DB_URL` y
las variables `LAEXCLUSIVA_DB_USER` y `LAEXCLUSIVA_DB_PASSWORD` con un rol
instalador de pruebas que pueda crear roles y conceder los permisos sobre las
tablas, y ejecuta:

```powershell
mvn "-Dlaexclusiva.test.postgres.commercialDeployment=true" "-Dtest=PostgresStartupVerifierIntegrationTest" test
```

El laboratorio de GitHub Actions de PR #30 y el escenario comercial autorizado
del PR #31 aprovisionan clústeres efímeros aislados, aplican el instalador y
exigen que las tres pruebas del verificador se ejecuten sin omisiones. En esa etapa, el
escenario comprobó las 20 migraciones hasta V116. El instalador vigente aplica
22 migraciones hasta V118. Para probarlo localmente, usa un clúster de ensayo con autenticación por contraseña (SCRAM),
una base vacía y el mismo instalador. Dos pruebas aíslan los permisos mediante
`SET LOCAL ROLE` y rollback.
El smoke test crea un rol temporal con `LOGIN` y privilegios mínimos,
comprueba que una contraseña incorrecta es rechazada, conecta directamente
como ese rol y registra y consulta un cliente en conexiones separadas.
También comprueba que el rol carece de permiso para eliminar usuarios o
modificar/borrar historiales financieros. Al terminar, elimina el cliente de
prueba y revoca y elimina el rol temporal.

## Respaldo y restauración de prueba obligatorios

Antes de intervenir una base con datos reales, acuerda una ventana de cambio,
confirma el servidor y la base, detén las escrituras de la aplicación y crea
un respaldo en un destino protegido. Este ejemplo restaura en una base nueva
de una instancia de ensayo aislada. Sustituye el puerto y los nombres por los
de tu entorno. Usa las herramientas cliente de una versión compatible.

```powershell
pg_dump -h localhost -p 5432 -U rol_respaldo -d la_exclusiva --format=custom --file=la_exclusiva_previo.dump
createdb -h localhost -p 55432 -U rol_restauracion la_exclusiva_restauracion
pg_restore -h localhost -p 55432 -U rol_restauracion -d la_exclusiva_restauracion --exit-on-error --single-transaction la_exclusiva_previo.dump
```

Comprueba el código de salida de cada comando antes de continuar. Prepara en
ensayo los roles necesarios para restaurar propietarios y permisos, pues
`pg_dump` de una base no incluye las definiciones de roles del clúster.
Valida versiones, conteos e integridad de clientes, ventas, cartera y stock,
y comprueba el acceso con el rol aplicativo. Ensaya la actualización prevista
sobre la copia restaurada y registra el resultado antes de autorizar el cambio
en la base real. El instalador limpio se reserva para bases vacías. Si ya hay
datos, identifica las versiones aplicadas y prepara un plan de actualización y
registro del historial a partir de la evidencia de esa base.

## Prevalidaciones de V110 y V111

Antes de aplicar V110, ejecuta esta consulta de solo lectura. Usa la misma normalización que la migración y devuelve los IDs que requieren revisión.

```sql
WITH normalized AS (
    SELECT id,
           regexp_replace(regexp_replace(phone, '[[:space:]]', '', 'g'), '^\+', '') AS normalized_phone,
           regexp_replace(phone, '[[:space:]]', '', 'g') ~ '^[+]?[0-9]{1,50}$' AS valid
    FROM customer
), duplicates AS (
    SELECT normalized_phone
    FROM normalized
    WHERE valid
    GROUP BY normalized_phone
    HAVING count(*) > 1
)
SELECT id, 'FORMATO_INVALIDO' AS issue
FROM normalized
WHERE valid IS NOT TRUE
UNION ALL
SELECT n.id, 'DUPLICADO' AS issue
FROM normalized n
JOIN duplicates d USING (normalized_phone)
WHERE n.valid
ORDER BY issue, id;
```

Confirma los teléfonos correctos con los responsables de los datos, corrige los registros afectados y vuelve a ejecutar la consulta. Aplica V110 cuando devuelva cero filas.

## Prevalidación de IDs antes de V111

Conserva un respaldo previo y respeta el orden estricto V110 → V111 → V112 → V113 → V114. Antes de aplicar V111, ejecuta esta consulta de solo lectura con la normalización de `uq_customer_id_normalized`.

```sql
SELECT btrim(regexp_replace(id, '[[:space:]]+', ' ', 'g')) AS normalized_id,
       count(*) AS conflict_count,
       array_agg(id ORDER BY id) AS historical_ids
FROM customer
GROUP BY btrim(regexp_replace(id, '[[:space:]]+', ' ', 'g'))
HAVING count(*) > 1
ORDER BY normalized_id;
```

Concilia manualmente los IDs de cada grupo y revisa sus referencias antes de ejecutar V111. Evita editar automáticamente IDs referenciados. Vuelve a ejecutar la consulta y aplica V111 cuando devuelva cero filas.

V111 fue la versión que incorporó límites de crédito. V113 archiva esa columna como `legacy_credit_limit` sin borrar sus valores. La aplicación deja de tratarla como autorización financiera; las ventas a crédito conservan su saldo individual en cartera. No asignes cupos nuevos ni alteres los valores archivados como parte de la operación normal.

V114 agrega únicamente la referencia opcional `beer_product.image_filename`, validada como hash SHA-256 con extensión PNG/JPG. Los bytes permanecen en la carpeta portable local (`LAEXCLUSIVA_PRODUCT_IMAGES_DIR`); no se eliminan ni modifican imágenes o referencias históricas.

## Contrato posterior a PR #30 y PR #31

El PR #30 integró el instalador, la matriz de permisos y `PostgresStartupVerifier`.
La integración de esta rama los actualiza al esquema V114: el instalador aplica y registra 18
migraciones; el verificador exige las versiones V113 y V114, `customer.legacy_credit_limit`,
`beer_product.image_filename` y la ausencia de `customer.credit_limit`. El laboratorio aislado
valida la conservación de un cupo histórico antes de V113, las imágenes nulas y permitidas, y el
rechazo SQL de rutas/extensiones inválidas. El escenario comercial de Actions está ligado solo al
PR #31 y comprueba el mismo instalador y las tres pruebas de rol/login del verificador.

La matriz no concede `UPDATE` o `DELETE` general sobre movimientos, pagos ni otros historiales
financieros. `UPDATE (id)` sobre `sale` se mantiene para el bloqueo de abonos, pero también permite
modificar esa columna: sigue pendiente proponer, revisar y probar un trigger protector. No se creó
una migración para ese trigger ni se afirma que el riesgo esté mitigado en producción.

La activación automática del verificador durante el arranque no forma parte de esta integración;
corresponde al siguiente PR de Jesús (`feature/jesus-commercial-startup`). No aplicar estas
migraciones a una base existente como parte de esta validación; las pruebas de instalación usan un
clúster efímero y una base vacía.

La última corrida general del 2026-11-28 terminó `BUILD SUCCESS` con Microsoft JDK 17.0.18 y
Maven 3.10.0: 936 pruebas, 912 aprobadas, cero fallidas, cero errores y 24 omitidas. De ellas,
47 integraciones PostgreSQL se ejecutaron en el laboratorio temporal de aplicación y pasaron;
21 pruebas optativas PostgreSQL y tres pruebas del verificador fueron omitidas en esa corrida.
Estas tres pruebas del verificador sí pasaron 3/3 en la corrida de despliegue descrita arriba.

## Medios de pago históricos

Los recibos de caja históricos sin medio informado conservan `NULL`. Las llamadas compatibles que omiten el medio usan `OTRO`; los abonos generales históricos se pueden reintentar con ese valor sin cambiar el recibo original.

## Validación CI posterior a V113/V114

El laboratorio efímero del PR #31 en el HEAD `cbd54cd68269b64ff419580f6a128539384da592` ejecutó
122 pruebas PostgreSQL reales con PostgreSQL 18 y Java 17: **122 aprobadas, cero fallidas, cero
errores y cero omitidas**. El escenario comercial verificó las 18 migraciones del instalador, la
preservación histórica de V113, las restricciones de imagen de V114 y el rechazo de una segunda
instalación sobre el esquema ya creado. El check general de Maven reportó 936 pruebas, con 71
omitidas porque no configura el laboratorio PostgreSQL; no se contaron como aprobadas. El primer
intento CI se detuvo antes de las pruebas por una carpeta `.github` ausente en el volumen temporal;
la copia del laboratorio se corrigió y una regresión valida que incluya el workflow.

### Cambio de V114 para referencia de imagen (2026-11-28)

En esta rama V114 agrupa `ALTER TABLE` para `beer_product.image_filename`, la restricción
`ck_beer_product_image_filename` y el comentario en `BEGIN`/`COMMIT`. No se modifican migraciones
anteriores. El permiso aplicativo complementario se concede por columna (`UPDATE (image_filename)`)
en `database/README.md`; el smoke del rol aplicativo verifica la operación permitida y el rechazo de
escrituras en columnas restantes. Los laboratorios efímeros de CI del HEAD
`74346e7def62c027b8d14a3670a467a3fabe3925` aplicaron y verificaron V114 bajo PostgreSQL 18; ambos
terminaron 122/122 pruebas PostgreSQL aprobadas. El resultado no autoriza repetir la migración en
una base persistente.

## Obligaciones generales individuales (V115)

Aplica V115 después de V114 y registra la versión en `schema_migration` si
actualizas una instalación existente. El instalador actual registra las 20
versiones al preparar un esquema vacío.

V115 crea `customer_general_obligation` y un vínculo nullable en
`customer_general_debt_movement`. Los movimientos previos conservan
`obligation_id IS NULL`. El saldo histórico disponible se obtiene del saldo
agregado del cliente menos la deuda por ventas y los pendientes individuales.
Así conserva saldos de apertura que puedan preceder al libro histórico.
La consulta histórica contiene exclusivamente movimientos sin obligación.

JavaFX puede obtener `CustomerGeneralObligationService` desde
`ApplicationServices.generalObligations()` en PostgreSQL y en memoria.
Usa `create(session, customerId, concept, amount, key)`,
`pay(session, obligationId, amount, method, key)` y
`findByCustomer(session, customerId)`. El servicio revalida la sesión con
su autoridad, deriva la identidad del actor y exige los permisos
`REGISTER_GENERAL_DEBT`, `REGISTER_PAYMENT` y `VIEW_PORTFOLIO`,
respectivamente. Las variantes sin sesión explícita requieren un ámbito
autorizado por la misma autoridad. El abono histórico sigue en `generalDebt().registerPayment`,
limitado al saldo histórico disponible. Reutiliza la clave al reintentar una
operación y genera otra para una operación nueva.

## Nombre histórico del producto en líneas de venta (V116)

Aplica V116 después de V115. La columna nullable `sale_line.historical_product_name`
conserva el nombre capturado al vender. Las filas existentes quedan con `NULL` y
conservan su `product_id`. El instalador registra V116 en `schema_migration`.

## Identidad persistente de quien registra la venta (V117)

[`V117__sale_registered_by_user_id.sql`](V117__sale_registered_by_user_id.sql) se
aplica después de V116 y antes de V118. Añade
`public.sale.registered_by_user_id` como `BIGINT` nullable con una clave foránea
a `public.user_account(id)` y `ON DELETE RESTRICT`. El campo conserva la cuenta
autenticada que registró la venta. `sale.seller_id` identifica al vendedor
asignado. Las ventas anteriores mantienen `NULL` sin reasignación de actores.
El instalador registra V117 en `public.schema_migration`. La versión operativa
vigente es V118; el procedimiento incremental actual está en
[V117 a V118](../../docs/operational-backup-restore.md#ensayo-incremental-de-v117-a-v118).

## Obligaciones y pagos explícitos a proveedores (V118)

V118 añade `supplier_obligation` y `supplier_obligation_payment`. El importe
original solo se registra cuando una persona autorizada confirma un soporte o
saldo del proveedor; crear un pedido o recibir mercancía no genera una deuda.
Los pagos parciales guardan actor, fecha, medio, huella idempotente y referencia
única al egreso de `cash_movement`. `paid_amount` se actualiza en la misma
transacción que el abono y el movimiento de caja. El permiso aplicativo puede
consultar, insertar y actualizar la obligación, pero solo consultar e insertar
abonos; no se concede `UPDATE` o `DELETE` sobre sus historiales.

V118 no define vencimientos, intereses, descuentos, impuestos, condiciones de
crédito, valores por producto ni automatismos desde recepción. `purchase_order_id`
es opcional y debe pertenecer al mismo proveedor. Para una base existente,
respalda primero y ensaya V118 sobre una copia aislada V117. Tras aplicar el DDL
con `ON_ERROR_STOP`, comprueba las dos tablas, los constraints del libro de caja
y los valores de `schema_migration`; luego registra la versión una sola vez. Si
el DDL se confirma y falla el registro, detén el proceso y comprueba el esquema
antes de insertar el registro de versión; no vuelvas a ejecutar el DDL.

El respaldo operativo vigente exige V118 y ensaya restauraciones del esquema
completo. La guía de actualización incremental está en
[V117 a V118](../../docs/operational-backup-restore.md#ensayo-incremental-de-v117-a-v118).
