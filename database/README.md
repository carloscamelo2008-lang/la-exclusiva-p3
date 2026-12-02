# PostgreSQL y JDBC

La operación comercial usa PostgreSQL mediante JDBC y falla cerrada si faltan configuración, conexión o esquema. El modo `memory` se reserva para pruebas y recorridos controlados explícitamente; nunca se elige por omisión. Las conexiones productivas y de pruebas usan variables distintas para reducir el riesgo de apuntar a una base equivocada.

## Configuración

| Variable | Uso |
|---|---|
| `LAEXCLUSIVA_PERSISTENCE_MODE` | `postgres` (predeterminado); `memory` únicamente por selección explícita |
| `LAEXCLUSIVA_DB_URL` | URL de la base a la que se conectará la aplicación |
| `LAEXCLUSIVA_TEST_DB_URL` | URL exclusiva para pruebas de integración; valida el nombre `la_exclusiva_test` |
| `LAEXCLUSIVA_DB_USER` | Usuario PostgreSQL |
| `LAEXCLUSIVA_DB_PASSWORD` | Contraseña PostgreSQL, solo en el entorno del proceso |
| `LAEXCLUSIVA_PRODUCT_IMAGES_DIR` | Carpeta local persistente de fotografías PNG/JPEG content-addressed |
| `LAEXCLUSIVA_REPORTS_DIR` | Carpeta local persistente de estados de cuenta PDF |

Ejemplos de nombres de base (no copiar una URL de desarrollo al proceso de pruebas):

```text
Aplicación local: jdbc:postgresql://localhost:5432/la_exclusiva
Pruebas locales:  jdbc:postgresql://localhost:5432/la_exclusiva_test
```

En PowerShell, conserva la contraseña fuera del historial y no la escribas en documentos:

```powershell
$env:LAEXCLUSIVA_PERSISTENCE_MODE = 'postgres'
$env:LAEXCLUSIVA_DB_URL = 'jdbc:postgresql://localhost:5432/la_exclusiva'
$env:LAEXCLUSIVA_DB_USER = 'usuario_local'
# Carga LAEXCLUSIVA_DB_PASSWORD desde un almacén privado del usuario.
```

Para las pruebas automatizadas, define `LAEXCLUSIVA_TEST_DB_URL` con la base aislada `la_exclusiva_test` y las variables de usuario/contraseña en el proceso Maven. Las pruebas PostgreSQL optativas se omiten si falta la URL; si se proporciona otro nombre de base, deben fallar antes de ejecutar SQL. Nunca uses datos reales en los fixtures.

## Migraciones

Las migraciones son SQL versionado, no se ejecutan automáticamente al iniciar la aplicación. El conjunto actual del repositorio incluye `V001`, `V002`, `V004` y `V100`–`V118`; los saltos de numeración son intencionales. La ruta aplicada por el laboratorio se declara en `database/validation/identity/application.psql`; los requisitos de cada versión están en sus encabezados y en el [contrato JDBC](jdbc-integration-contract.md). Antes de aplicar una migración, verifica manualmente el servidor, el nombre de base y el estado de esquema. No repitas una versión ya aplicada. Para pruebas que puedan insertar o limpiar fixtures, utiliza exclusivamente una base ficticia y aislada `la_exclusiva_test` o el laboratorio efímero de CI.
### Instalación comercial y rol aplicativo

En una base local nueva, con el esquema `public` vacío, confirma el servidor, puerto,
base y rol instalador. Desde la raíz del repositorio ejecuta:

```powershell
psql -X -h localhost -p 5432 -U rol_instalador -d la_exclusiva -f database/deployment/install.psql
```

El instalador aplica las 22 migraciones en el orden comprobado, termina en
`V118` y registra cada versión una sola vez en `public.schema_migration`.
Conserva el orden anterior y aplica V118 después de V117.
La precondición de esquema vacío y `ON_ERROR_STOP` hacen que rechace
bases preexistentes y se detenga ante un error. Las migraciones conservan sus
transacciones individuales; si una falla después de otras ya confirmadas, la
ejecución se detiene y el historial final no se registra. No reintentes el
instalador sobre esa base parcialmente aplicada. Consulta [el procedimiento
de respaldo y actualización](migrations/README.md) antes de intervenir una
base existente. Para operar, configura un rol aplicativo separado como se
documenta a continuación.

Como administrador PostgreSQL, crea un rol de inicio de sesión dedicado, sin
superusuario, creación de bases, creación de roles ni membresía en el rol dueño.
Asigna la contraseña interactivamente con `\password la_exclusiva_app` en `psql` y
proporciónala al proceso de aplicación mediante un almacén privado. El rol
instalador conserva la propiedad y el DDL. Este ejemplo usa la base `la_exclusiva`
y debe ejecutarse conectado a ella:

```sql
CREATE ROLE la_exclusiva_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
GRANT CONNECT ON DATABASE la_exclusiva TO la_exclusiva_app;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO la_exclusiva_app;

GRANT SELECT ON public.schema_migration TO la_exclusiva_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.customer TO la_exclusiva_app;
GRANT SELECT, INSERT, UPDATE ON public.user_account, public.seller, public.customer_general_obligation,
    public.product_price, public.inventory_item, public.supplier, public.purchase_order,
    public.purchase_order_line, public.customer_collection_profile,
    public.customer_collection_reminder TO la_exclusiva_app;
GRANT SELECT, INSERT ON public.beer_product, public.sale, public.sale_line,
    public.sale_payment, public.customer_general_debt_movement, public.stock_movement,
    public.cash_movement, public.goods_receipt, public.goods_receipt_line,
    public.customer_collection_follow_up, public.administrative_audit_event,
    public.supplier_obligation_payment TO la_exclusiva_app;
GRANT UPDATE (image_filename) ON public.beer_product TO la_exclusiva_app;
GRANT UPDATE (id) ON public.sale TO la_exclusiva_app;
GRANT SELECT, INSERT ON public.supplier_obligation TO la_exclusiva_app;
GRANT UPDATE (paid_amount) ON public.supplier_obligation TO la_exclusiva_app;
```

| Tabla en `public` | Permisos requeridos | Uso JDBC |
|---|---|---|
| `schema_migration` | SELECT | Comprobar la versión instalada |
| `customer` | SELECT, INSERT, UPDATE, DELETE | Mantener clientes y saldos, y eliminar según las reglas del repositorio |
| `user_account` | SELECT, INSERT, UPDATE | Gestionar cuentas, estado y credenciales |
| `seller` | SELECT, INSERT, UPDATE | Registrar, consultar y cambiar el estado |
| `beer_product` | SELECT, INSERT, UPDATE (`image_filename`) | Registrar y consultar productos; actualizar únicamente la referencia de fotografía |
| `product_price` | SELECT, INSERT, UPDATE | Registrar y modificar precios |
| `inventory_item` | SELECT, INSERT, UPDATE | Crear, consultar y ajustar existencias |
| `stock_movement` | SELECT, INSERT | Registrar y consultar movimientos de inventario |
| `sale` | SELECT, INSERT, UPDATE (id) | Guardar y consultar ventas y bloquear su cabecera al registrar abonos |
| `sale_line` | SELECT, INSERT | Guardar y consultar líneas de venta |
| `sale_payment` | SELECT, INSERT | Registrar y consultar abonos de venta |
| `customer_general_debt_movement` | SELECT, INSERT | Registrar y consultar movimientos de cartera |
| `customer_general_obligation` | SELECT, INSERT, UPDATE | Abrir obligaciones y actualizar el saldo de abonos dirigidos |
| `cash_movement` | SELECT, INSERT | Registrar movimientos y consultar caja |
| `supplier` | SELECT, INSERT, UPDATE | Mantener proveedores |
| `purchase_order` | SELECT, INSERT, UPDATE | Crear pedidos y cambiar su estado |
| `purchase_order_line` | SELECT, INSERT, UPDATE | Registrar líneas y ajustar las unidades recibidas |
| `goods_receipt` | SELECT, INSERT | Registrar y consultar recepciones |
| `goods_receipt_line` | SELECT, INSERT | Registrar y consultar detalles de recepción |
| `customer_collection_profile` | SELECT, INSERT, UPDATE | Mantener preferencias de cobranza |
| `customer_collection_reminder` | SELECT, INSERT, UPDATE | Registrar avisos y actualizar su estado de entrega |
| `customer_collection_follow_up` | SELECT, INSERT | Registrar y consultar seguimientos |
| `administrative_audit_event` | SELECT, INSERT | Registrar y consultar eventos de auditoría |
| `supplier_obligation` | SELECT, INSERT, UPDATE (`paid_amount`) | Registrar obligaciones confirmadas y actualizar únicamente su saldo pagado |
| `supplier_obligation_payment` | SELECT, INSERT | Registrar abonos idempotentes con actor y egreso de Caja |

`UPDATE (id)` permite el `SELECT … FOR UPDATE` de Ventas. PostgreSQL también
permite actualizar esa columna con la misma concesión. El repositorio la
utiliza únicamente para bloquear la fila y serializar los abonos, pero ese
privilegio por sí solo no impide cambiar la clave primaria. Sigue pendiente
proponer, revisar e implementar un trigger `BEFORE UPDATE OF id ON public.sale`
que rechace cambios cuando `NEW.id IS DISTINCT FROM OLD.id`, y probarlo con el
rol aplicativo. No se ha creado esa migración ni debe considerarse protegida
esa operación en producción hasta completar la mitigación.

La baja operativa de usuarios pasa por `UserManagementService.setActive(..., false)`
y `UserRepositoryJdbc.update(...)`, que persiste `active = false`. El método
`UserRepositoryJdbc.delete()` existe por el contrato de `UserRepository` y sus
pruebas aisladas, pero el rol aplicativo carece de `DELETE` sobre
`public.user_account`; el producto comercial no crea cuentas demo.

Si el rol ya recibió concesiones más amplias, revoca las sobrantes antes de
aplicar esta matriz. `GRANT` agrega permisos y deja vigentes los anteriores.
Comprueba también permisos efectivos heredados de `PUBLIC` u otras membresías.

`PostgresStartupVerifier.verify()` valida la conexión, las tablas y columnas
requeridas para el esquema V118, incluidas `public.sale.registered_by_user_id`,
`public.supplier_obligation` y `public.supplier_obligation_payment`, y la presencia explícita de V113 a V118 en
`schema_migration` y los privilegios requeridos. El arranque comercial lo
ejecuta en segundo plano antes de habilitar el login o el asistente de alta.
El asistente solo aparece si `public.user_account` está vacía. El alta y su
evento de auditoría se confirman en la misma transacción.

El laboratorio de composición de la aplicación instala migraciones sin crear
`schema_migration`; el escenario comercial separado ejecuta el instalador y
comprueba el historial de las 22 versiones hasta V118. Antes de ejecutar pruebas con
escrituras, verifica servidor, base y esquema, y usa exclusivamente
`la_exclusiva_test` en un laboratorio aislado.

La validación del 2026-11-28 usó clústeres temporales PostgreSQL 18.6. El
escenario de despliegue aplicó V001, V004, V002 y V100–V114, comprobó 18
versiones sin duplicados, rechazó una segunda instalación en un esquema no
vacío y pasó `PostgresStartupVerifierIntegrationTest` 3/3. Un clúster de
aplicación separado ejecutó `mvn clean verify` con Java 17: 936 pruebas, 912
aprobadas, cero fallidas, cero errores y 24 omitidas; Surefire confirma 47
pruebas PostgreSQL reales aprobadas. Las omisiones no se contaron como éxitos;
su detalle consta en `sales-jdbc-integration.md`.

Las migraciones V107 y V108 agregan respectivamente preferencias/seguimiento de cobranza y auditoría administrativa. V109 añade identidad única del intento, propietario de instancia, evidencia cerrada del proveedor y estado de conciliación. También convierte los avisos históricos `SENDING` y `FAILED/PROVIDER_FAILED` a un estado incierto para evitar reenvíos posiblemente duplicados. Dependen de las tablas de cliente e identidad existentes. No alteran el historial de clientes, ventas ni pagos. No se ejecutaron migraciones locales como parte de esa implementación.

V110 normaliza los teléfonos de clientes a dígitos ASCII, elimina espacios y el prefijo `+` de presentación, y crea el índice único `uq_customer_phone`. Antes de aplicarla, revisa los formatos históricos inválidos o los números que coincidan tras normalizar: la migración se revierte por completo si encuentra alguno. Las direcciones pueden repetirse.

V111 agregó cupos que fueron utilizados por una versión anterior para limitar ventas a crédito. V113 renombra esa columna a `legacy_credit_limit` y conserva sus valores; el campo deja de exponerse en el modelo y no limita el fiado nuevo, que se controla por el saldo de cada venta. El índice de ID normalizado conserva las claves históricas y requiere resolver previamente identificaciones equivalentes por espacios.

V112 agrega vendedores activos, responsables de operaciones y el medio de pago de caja. Las filas históricas conservan `NULL` cuando no consta el actor o el medio. En caja manual se registra el medio elegido en la interfaz.

V113 archiva sin borrar los valores existentes de cupo del cliente y renombra su restricción. No cambia IDs, clientes, ventas, saldos ni pagos. El arranque no la aplica: inclúyala en una ventana controlada de mantenimiento antes de actualizar el entorno comercial.

V114 agrega una referencia opcional y validada a la fotografía local del producto. El archivo se guarda fuera de la base en el almacén portable configurado por `LAEXCLUSIVA_PRODUCT_IMAGES_DIR`; el arranque no aplica migraciones ni crea imágenes ficticias.

## Respaldo y restauración

Haz un respaldo antes de una migración y durante una ventana con la aplicación cerrada. Guarda los archivos fuera del repositorio, en una ubicación con acceso restringido. `pg_dump -Fc` produce un archivo de formato custom; `-W` solicita la contraseña de forma interactiva, por lo que no se incluye en el comando ni en el historial:

```powershell
pg_dump -Fc -h localhost -p 5432 -U usuario_local -W -d la_exclusiva `
  -f 'D:\Respaldos\la_exclusiva-AAAA-MM-DD.dump'
pg_restore --list 'D:\Respaldos\la_exclusiva-AAAA-MM-DD.dump'
```

La restauración de prueba debe hacerse en **una base nueva y vacía con otro nombre**, nunca sobre la base existente. Cree el destino solo tras verificar que ese nombre no existe y que el servidor es el local autorizado. No use `--clean`, `--create` ni comandos que eliminen objetos. Después restaure y compruebe las tablas con lectura:

```powershell
createdb -h localhost -p 5432 -U usuario_local -W la_exclusiva_restore_AAAA_MM_DD
pg_restore -h localhost -p 5432 -U usuario_local -W `
  --no-owner --no-privileges -d la_exclusiva_restore_AAAA_MM_DD `
  'D:\Respaldos\la_exclusiva-AAAA-MM-DD.dump'
psql -h localhost -p 5432 -U usuario_local -W -d la_exclusiva_restore_AAAA_MM_DD `
  -c "SELECT current_database(), count(*) FROM public.customer"
```

El archivo PostgreSQL no incluye fotografías ni PDFs. Respalda por separado las carpetas configuradas por `LAEXCLUSIVA_PRODUCT_IMAGES_DIR` y `LAEXCLUSIVA_REPORTS_DIR` con la aplicación cerrada; conserva sus permisos y confidencialidad. Una restauración real debe ensayarse primero en el destino aislado y revisarse por Carlos. Este procedimiento está documentado, pero **esta rama no ejecutó `pg_dump`, `createdb` ni `pg_restore`**.

## Capas de persistencia

- `DatabaseConfig` valida configuración y separa URL de aplicación y pruebas.
- `JdbcConnectionProvider` comparte la conexión transaccional activa.
- `JdbcTransactionManager` coordina commit, rollback y lecturas consistentes.
- Repositorios JDBC encapsulan SQL parametrizado; los servicios conservan las reglas de negocio.
- `ApplicationServices` construye la composición elegida. En PostgreSQL identidad, compras, ventas, cartera, caja, seguimiento y auditoría comparten el proveedor JDBC cuando el contrato lo requiere.

Ejecutar verificación automatizada:

```powershell
mvn clean verify
```

Las pruebas unitarias no requieren PostgreSQL. La lista de suites optativas y la última evidencia real deben consultarse en Surefire y en la documentación de validación; `BUILD SUCCESS` por sí solo no indica que las integraciones se hayan ejecutado.

El workflow `identity-postgres` restaura la caché Maven Java 17 de GitHub Actions (`~/.m2/repository`), compartida por clave con el build Maven del PR, y copia solo ese directorio a la ruta temporal única del job. El laboratorio rechaza enlaces simbólicos y no copia `settings.xml` ni credenciales. El contenedor de preparación puede completar dependencias faltantes antes de crear PostgreSQL; después, los contenedores de pruebas montan el seed Maven en solo lectura, lo copian a su `/root/.m2` temporal y ejecutan Maven con `-o`. Así los ciclos PostgreSQL no descargan dependencias ni dependen de una conexión a Maven Central. El cache se limita a artefactos de build: no comparte la base, la red, secretos o sistema de archivos de PostgreSQL. No se agregan reintentos ciegos para HTTP 429; se reduce la descarga repetida reutilizando dependencias ya resueltas.

### Validación del laboratorio del PR #27

En el HEAD `ca6ddf9f84fef7392fc5b3b11709f92871062d03`, el workflow [Identity and purchases PostgreSQL laboratory, run 45302806390](https://github.com/carloscamelo2008-lang/la-exclusiva-p3/actions/runs/45302806390) terminó `success`; Maven Build también pasó en los eventos `pull_request` y `push`. El job ejecutó 113 pruebas PostgreSQL: identidad 26/26 en cada uno de dos ciclos, aplicación 60/60 y esquema incompleto 1/1; cero fallidas, errores u omitidas. El total está respaldado por aserciones de cantidad y resultado en `actions-lab.py`, no solo por el estado `BUILD SUCCESS`.

La ruta del laboratorio aplicó V109 después de las migraciones previas y comprobó la conversión de fixtures históricos `SENDING` y `FAILED/PROVIDER_FAILED` a conciliación requerida. El test PostgreSQL de conciliación SMTP y recuperación tras reinicio formó parte del conjunto de aplicación; la prueba de fixture que había fallado por el orden de limpieza pasó en esta ejecución. El job concluyó correctamente, ejecutó su paso de limpieza y publicó el artefacto sanitizado. PostgreSQL 18 y Java 17 se ejecutaron con imágenes fijadas por digest en un laboratorio efímero; no se usaron bases locales ni se envió SMTP real.

La causa de dos fallos anteriores fue HTTP 429 al descargar `maven-resources-plugin:3.4.0` de Maven Central, antes de comenzar las pruebas PostgreSQL. Se estabilizó el uso de dependencias restaurando la caché Maven del build de GitHub Actions y copiando solo `~/.m2/repository` a un directorio temporal único del job. Los contenedores de pruebas usan una copia montada en solo lectura y Maven offline (`-o`) después de la preparación. No se añadieron reintentos de red, se omitieron pruebas ni se compartieron credenciales o estado de base. La ejecución final no reprodujo HTTP 429.

## Protección de datos

No registrar contraseñas, cadenas de conexión completas, correos de clientes ni contenidos de documentos. La bitácora administrativa guarda actor, acción, objetivo, fecha y resultado cerrado, no hashes, tokens, SQL ni secretos. El correo real permanece deshabilitado por defecto. Las pruebas no envían comunicaciones reales.
