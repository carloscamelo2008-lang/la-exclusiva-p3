# Transformación comercial: estado y decisiones pendientes

**Corte de trabajo:** 29 de noviembre de 2026. El PR #31 fue integrado en `develop` mediante `8dfe3d380cf0bcf4973e693785fd059b7af9642e`. La siguiente ampliación de reportes está en revisión como PR #33.

## Cambios implementados en esta rama

- La composición de operación selecciona PostgreSQL por defecto y falla cerrada si faltan conexión, credenciales o esquema. El modo memoria exige selección explícita.
- Los datos ficticios de catálogo, clientes y usuarios se conservan solo como fixtures de pruebas. Se retiraron `--demo`, `initializeDemoAccounts` y la creación de usuarios demo del código productivo. La composición memory queda vacía y solo se selecciona explícitamente para pruebas; el arranque comercial predeterminado es PostgreSQL.
- Los clientes nuevos reciben un ID estable `CLI-<UUID>`. El formulario deja de pedir ID y cupo. V113 renombra el cupo histórico a `legacy_credit_limit` y conserva sus valores; las ventas nuevas no usan ese límite y el fiado permanece asociado a cada venta.
- La interfaz de recordatorios ya no presenta acciones de correo. La composición comercial rechaza `LAEXCLUSIVA_SMTP_ENABLED=true`; el seguimiento interno y el historial auditable permanecen.
- Los estados de cuenta PDF se guardan en una carpeta local configurable por `LAEXCLUSIVA_REPORTS_DIR`, con nombre único; la interfaz muestra la ruta y ofrece abrir la carpeta. El archivo es un informe de cartera, no facturación electrónica DIAN.
- El catálogo permite elegir una fotografía PNG/JPEG, valida tipo, decodificación, tamaño y dimensiones, la guarda por SHA-256 fuera de PostgreSQL y persiste solo una referencia. V114 añade la columna opcional con restricción SQL. La vista previa está disponible en inventario y ventas y muestra un estado alternativo cuando falta el archivo.
- El grupo de envase retornable permite escoger una opción existente o escribir una nueva.

La aplicación no carga ni importa datos reales del negocio. V113/V114 se validaron únicamente en clústeres PostgreSQL temporales y aislados. La integración con el instalador y `PostgresStartupVerifier` de Jesús se completó en la rama del PR #31 y quedó incorporada al merge indicado arriba; cualquier nueva activación o cambio de arranque pertenece al trabajo coordinado con Jesús.

## Alcance aún pendiente antes de afirmar que el sistema es comercialmente completo

1. **Identificación del cliente:** Carlos debe definir tipo de documento, obligatoriedad, normalización, longitudes y regla de unicidad. No se inventó una política ni se agregó un campo con validación supuesta.
2. **Trabajador como responsable de venta:** la pantalla conserva el contrato actual de vendedor y el registro histórico `sale.seller_id`. La asignación de cuenta a vendedor funciona para trabajadores; falta una migración y contrato revisados que identifiquen al usuario autenticado en cada venta y permitan que el administrador venda con su propia identidad sin fabricar un vendedor ni alterar referencias históricas.
3. **Obligaciones de deuda general:** la cartera actual conserva el libro agregado con categoría y no permite seleccionar una obligación específica al abonar. Se requiere un modelo de obligación/asignación y una estrategia explícita para saldos históricos cuyos pagos no pueden atribuirse con certeza. La categoría todavía aparece en el flujo existente.
4. **Cuentas por pagar a proveedores:** compras y recepción distinguen pedido de mercancía recibida, pero no hay todavía libro de obligaciones, pagos parciales, vencimientos ni responsables del pago. No se presuponen plazos, tasas o acuerdos.
5. **Costos y ganancias:** no se presenta utilidad como resultado comercial hasta disponer de costos de compra confiables y su regla histórica por producto/lote. Ventas y efectivo son métricas distintas.
6. **Fotografías reales:** las seis fotografías originales suministradas por Carlos se inspeccionaron y se copiaron sin transformación a `docs/assets/catalogo-productos/`, con manifiesto, dimensiones y SHA-256. Son recursos de entrega para Daniel; no están en `src/main/resources`, no se incorporan automáticamente al runtime y todavía no se guardaron referencias en productos ni en una base. El contrato existente permite que una persona autorizada importe una foto mediante `ProductImageStore`, guarde la referencia por el servicio del catálogo y la resuelva desde `%USERPROFILE%\La Exclusiva\Productos` (o `LAEXCLUSIVA_PRODUCT_IMAGES_DIR`); respaldar esa carpeta junto con PostgreSQL. El manifiesto registra que el producto visual “Águila Original 250 ml” corresponde por volumen al ID `AGUILITA_250`, cuyo nombre solo aparece en el fixture de pruebas `src/test/java/com/laexclusiva/model/InitialCatalog.java`; Carlos debe confirmar esa equivalencia antes de asignar la imagen.
7. **Datos auténticos, configuración y despliegue:** faltan el catálogo validado, cantidades/precios, clientes, proveedores, usuarios/vendedores y la configuración de la base del negocio. No se conectó a una base de negocio ni se preparó un instalador de Windows. El procedimiento SQL de instalación y el procedimiento de respaldo/restauración están documentados; el respaldo/restauración no se ejecutó ni ensayó.

## Validación inicial de la transformación (Registro 45)

- Microsoft JDK 17.0.18 y Maven 3.10.0.
- La batería dirigida de almacén de imágenes, controladores JavaFX/FXML, plan de laboratorio y repositorio JDBC terminó `BUILD SUCCESS`: **33 contabilizadas, 30 aprobadas y 3 integraciones PostgreSQL omitidas**, con 0 fallos y 0 errores. Las 3 omisiones corresponden a `ProductRepositoryJdbcPostgresIntegrationTest`, porque no se configuró `LAEXCLUSIVA_TEST_DB_URL`. La ejecución final completa incluye además la regresión de vista previa en ventas.
- La última `mvn clean verify` con Microsoft JDK 17.0.18 y Maven 3.10.0 terminó `BUILD SUCCESS`: **918 contabilizadas, 851 aprobadas, 0 fallidas, 0 errores y 67 omitidas**. Las 67 corresponden a integraciones PostgreSQL optativas sin URL/propiedades de laboratorio. Se generó el JAR.
- La primera verificación completa detectó un test visual antiguo que buscaba el control `emailField`, retirado junto con la UI de correo. Se actualizó la lista del test a los controles internos actuales; `CollectionDashboardVisualTest` pasó 4/4 en la corrida final.
- Una verificación posterior llegó a generar los 918 reportes sin fallos, pero Surefire terminó con un error no reproducible al iniciar un fork; no hubo dump ni reporte de error individual. La repetición con `mvn -e clean verify` terminó correctamente y reportó los mismos totales.
- Docker no está instalado y no hay digest/secret del laboratorio configurados. No se ejecutó PostgreSQL real, no se aplicaron V113/V114 y no se modificó ninguna base local, compartida o productiva.
- `py -3` informó que no hay Python instalado; por eso tampoco se ejecutó el lanzador `actions-lab.py`. La secuencia y restricciones SQL sí tienen pruebas estáticas Java, pero esto no sustituye el laboratorio PostgreSQL.
- JavaFX/FXML se ejercitó mediante pruebas automatizadas, incluidas carga de imagen en inventario/ventas, nuevo grupo retornable y layouts de alerta/cartera; no se realizó un recorrido manual visual de escritorio en esta intervención.

## Configuración local

Para operación persistente, define `LAEXCLUSIVA_PERSISTENCE_MODE=postgres`, `LAEXCLUSIVA_DB_URL`, `LAEXCLUSIVA_DB_USER` y `LAEXCLUSIVA_DB_PASSWORD` en el proceso de la aplicación. Verifica y aplica manualmente las migraciones requeridas en una ventana controlada; el arranque no las ejecuta.

En una base vacía, el primer administrador usa `LAEXCLUSIVA_INITIAL_ADMIN_USERNAME` (por defecto `admin`) y `LAEXCLUSIVA_INITIAL_ADMIN_PASSWORD`, que debe cumplir la política existente. El bootstrap no recrea ni reemplaza cuentas. Mantén la contraseña fuera del repositorio, la línea de comandos compartida y la bitácora.

Configura `LAEXCLUSIVA_PRODUCT_IMAGES_DIR` y `LAEXCLUSIVA_REPORTS_DIR` a carpetas incluidas en el procedimiento de respaldo del equipo. Si no se definen, se usan subcarpetas persistentes bajo el perfil del usuario.

## Revisión humana requerida

- Carlos: definir política de documento de identidad, confirmar la asociación “Águila Original” / `AGUILITA_250`, aportar datos comerciales validados y revisar/ensayar el procedimiento de respaldo y restauración en una base aislada.
- Jesús: revisar el contrato/migraciones propuestos para identidad de actor de venta, obligaciones generales individualizadas y cuentas por pagar antes de habilitar esas escrituras.
- Daniel: revisar el manifiesto de `docs/assets/catalogo-productos/` e integrar su visualización conservando los controles y contratos actuales de Inventario y Ventas; el staging no cambia FXML ni comportamiento JavaFX.
- Equipo: revisar V113/V114 y autorizar cualquier despliegue con una ventana controlada; las pruebas locales aisladas no autorizan aplicarlas a una base comercial.

## Actualización de coordinación y validación (2026-11-28)

### Recursos visuales preparados

Se copiaron seis imágenes JPEG originales a `docs/assets/catalogo-productos/`. Las copias conservan el SHA-256 de origen y el manifiesto contiene el ID existente propuesto para cada producto. No se modificaron los originales, no se recortaron ni comprimieron imágenes, no se inventaron precios o cantidades y no se tocaron el catálogo ni la interfaz. La carpeta contiene material de coordinación documental, no recursos runtime. La imagen `costena_bacana_330ml.jpeg` conserva su extensión original; al importarla, el almacén existente normaliza el nombre derivado del hash a `.jpg`.

La carpeta de origen también incluía un ZIP con esos seis nombres; se inspeccionaron sus entradas y se usaron las seis imágenes sueltas, sin duplicar el archivo ZIP en el repositorio.

### Validación PostgreSQL aislada

- Se utilizó un clúster PostgreSQL 18.6 temporal, enlazado solo a `127.0.0.1:55432`, con la base `la_exclusiva_test` y el usuario técnico del laboratorio. El clúster quedó aislado bajo `%LOCALAPPDATA%\Temp`; el servicio local del puerto 5432 y cualquier base existente, incluida `la_exclusiva`, no se usaron ni modificaron.
- El script `database/validation/identity/application.psql` aplicó V001, V004, V002 y V100–V114 únicamente al clúster temporal. Sus verificaciones de conservación del cupo histórico V113 y de restricción de referencias de imágenes V114 finalizaron correctamente. Las pruebas automatizadas usaron fixtures de laboratorio; no se cargaron datos reales.
- Con Microsoft JDK 17.0.18 y Maven 3.10.0, `mvn -e clean verify` terminó en **BUILD FAILURE**: **918 pruebas, 873 aprobadas, 3 fallidas, 10 con error y 32 omitidas**. Surefire muestra 36 pruebas de integración PostgreSQL ejecutadas: 23 aprobadas, 3 fallidas y 10 con error. Las 32 omitidas son integraciones optativas que requieren autorización/configuración específica; no se cuentan como aprobadas. No se generó un artefacto nuevo porque la fase de pruebas detuvo la verificación.
- Las suites automatizadas `ProductImageStoreTest` (2/2) e `InventoryControllerReviewRegressionTest` (5/5) pasaron. Esto no acredita una revisión visual manual ni que estas seis fotos ya se vean en la aplicación.

### Hallazgos del primer `clean verify` (antes de corregir)

1. **Regresión de lectura JDBC:** `ProductRepositoryJdbc.readProduct(ResultSet)` lee `image_filename`, pero `InventoryRepositoryJdbc.INVENTORY_SELECT` no proyecta esa columna. PostgreSQL reportó `The column name image_filename was not found in this ResultSet`. Esto causa errores en lecturas de inventario y movimientos y bloquea escenarios de operaciones financieras/ventas que consultan existencias. La corrección técnica probable es incluir `p.image_filename` en esa proyección y añadir una regresión PostgreSQL para dicho lector. No se modificó el DAO compartido porque su revisión debe coordinarse con Jesús; el defecto debe resolverse antes de afirmar que inventario/ventas PostgreSQL están validados.
2. **Aserción de escala monetaria:** `CustomerCrudPostgresIntegrationTest.editsAndDeletesWithPhoneAndReferenceConstraints` compara `BigDecimal.ZERO` con el valor SQL `0.00` mediante igualdad sensible a escala. Los valores numéricos son equivalentes; la regresión observada está en la aserción del test. El ajuste propuesto es comparar numéricamente (`compareTo`) o usar una expectativa de escala compatible. No se alteró el contrato financiero.
3. Los fallos y errores restantes de las suites PostgreSQL son consecuencias en cascada de la columna ausente: inventario, movimientos, rollback financiero y flujos de venta JDBC. No se atribuyen a fallos independientes de consistencia transaccional.

### Impacto de los siete commits locales

Los siete commits originales permanecen intactos en `feature/commercial-transformation`. La tabla identifica las áreas que necesitan revisión cruzada antes de integrar:

| Commit | Área modificada | Revisión de coordinación |
|---|---|---|
| `8f19bfb` | Arranque, `App`, `ApplicationServices` y composición de persistencia | Revisar con quien mantenga la composición JavaFX; afecta el límite entre arranque, autenticación y persistencia. |
| `6d4672a` | Retiro de datos demo del arranque productivo | Coordinar si se cambia el flujo de inicio/demo; no cambia la carga de negocio. |
| `a3cc8a4` | Cliente, ventas y V113 para retirar el cupo nuevo | Revisión de Jesús requerida por el contrato financiero y la migración histórica. |
| `4da86e8` | Cartera, controlador/FXML, PDF local y correo desactivado | Revisión de Daniel por FXML/controlador; conservar el contrato visual y eventos existentes. |
| `28ea81c` | Referencias de imagen, repositorios, inventario/ventas, FXML y V114 | Revisión de Daniel por visualización; revisión de Jesús por persistencia/migración y consultas JDBC. El error de `image_filename` quedó expuesto por integración. |
| `f41b237` | Documentación y scripts del laboratorio | Coordinación; comprobar scripts y documentación con el responsable del laboratorio. |
| `04fd4c6` | Bitácora y documentación del estado | Solo documentación; conservar el registro histórico. |

No se ejecutó un recorrido manual de escritorio. El inicio visual en JavaFX, la asignación real de las imágenes, la comprobación de permisos desde una sesión abierta y la actualización visual posterior a una carga quedan pendientes; las pruebas FXML no sustituyen esas comprobaciones.

## Cierre de regresiones PostgreSQL (2026-11-28)

### Causas raíz y correcciones

El análisis de los reportes Surefire de la primera corrida encontró 13 resultados adversos:

1. **Diez resultados** (errores de lectura y una aserción de tipo de excepción derivada) venían de `InventoryRepositoryJdbc.INVENTORY_SELECT`, que no devolvía `p.image_filename` aunque el mapper compartido `ProductRepositoryJdbc.readProduct` lo exige. Eso afectó lecturas de inventario y, en cascada, rollback financiero y ventas JDBC.
2. **Dos resultados** (un error de lectura y una aserción de tipo de excepción derivada) tenían la misma causa raíz en `StockMovementRepositoryJdbc.MOVEMENT_SELECT`, otra consulta que reconstruía el producto con el mapper compartido sin proyectar `image_filename`.
3. **Un fallo de aserción** comparaba `BigDecimal.ZERO` con `0.00` mediante igualdad sensible a escala. No indicaba diferencia de valor monetario.

Se aplicó la corrección mínima en ambas consultas, sin cambiar el mapper, la semántica del inventario ni la lógica financiera. Se añadió una regresión PostgreSQL para `findByProductId`, `findAll` y `findByProductIdForUpdate` que conserva la referencia de imagen; el historial de movimientos ahora comprueba también la referencia reconstruida. En `CustomerCrudPostgresIntegrationTest` el saldo y el cupo legado se comparan numéricamente con `compareTo`.

La ampliación de las integraciones optativas reveló dos defectos exclusivos de fixtures de prueba: la limpieza JavaFX intentaba borrar las cuentas QA antes de quitar sus eventos de auditoría con FK `RESTRICT`, y el teléfono ficticio contenía letras hexadecimales. La limpieza ahora elimina eventos únicamente de esos usuarios QA antes de borrar las cuentas, y el fixture genera un teléfono solo con dígitos. No se modificó lógica productiva JavaFX ni diseño/FXML.

### Verificación final

- Se creó un clúster PostgreSQL 18.6 nuevo y temporal en `127.0.0.1:55432`, con `la_exclusiva_test`, propietario de laboratorio y nombre de clúster verificado. `application.psql` aplicó V001, V004, V002 y V100–V114 en ese clúster; las validaciones V113/V114 pasaron. No se usó el servicio existente en 5432 ni se conectó a `la_exclusiva` o a una base comercial.
- Con Microsoft JDK 17.0.18 y Maven 3.10.0, `mvn -e clean verify` terminó **BUILD SUCCESS**: **919 pruebas, 898 aprobadas, 0 fallidas, 0 errores y 21 omitidas**. Se generó `target/la-exclusiva-p3-1.0-SNAPSHOT.jar`.
- Surefire registra 68 casos de prueba en suites PostgreSQL: **47 se ejecutaron y aprobaron; 21 se omitieron**. Las omisiones pertenecen a `AccountInstance` (3), `ActiveSellerConcurrency` (6) y `UserSecurityVersion` (11), cuyas barreras exigen el puerto 5432 ocupado por el servicio local, y `IncompleteIdentitySchema` (1), que requiere una base separada con esquema deliberadamente incompleto. No se contaron como aprobadas.
- La batería dirigida de los siete escenarios de integración relevantes (`CustomerCrud`, finanzas, composición `IdentityApplication`, inventario, ventas JDBC, movimientos e identidad JavaFX) terminó **25/25**, sin fallos, errores ni omisiones.
- Una consulta final de solo lectura confirmó que `user_account`, `administrative_audit_event`, `customer`, `seller`, `beer_product`, `supplier`, `sale` y `stock_movement` quedaron en cero en el laboratorio. No se limpió ninguna tabla en otra base. El clúster efímero se detuvo al terminar; sus archivos temporales permanecen en `%LOCALAPPDATA%\Temp`.
- Persisten advertencias no bloqueantes del modelo efectivo OpenJFX y de carga JavaFX desde un módulo sin nombre. Los stack traces de pruebas que simulan fallos de interfaz son esperados; Surefire las contabilizó como aprobadas.

## Integración del PR #30 y validación actualizada del PR #31 (2026-11-28)

- Se retiraron `--demo`, `initializeDemoAccounts` y el bootstrap de cuentas ficticias. `ApplicationServices.inMemory()` ya no precarga catálogo; `InitialCatalog` y las cargas interactivas quedaron en `src/test`. El JAR comercial no incluye ese fixture. PostgreSQL continúa como persistencia predeterminada y el bootstrap de administrador solo actúa cuando el repositorio seleccionado está vacío.
- El refresco manual de alertas siempre muestra una confirmación tras una consulta exitosa; si la consulta falla se conserva el mensaje de error y no se publica un éxito.
- El estado de cuenta y el texto de aviso describen los pagos por su registro y confirmación en el sistema, sin afirmar que un correo aplique la deuda. El PDF sigue identificándose como informe comercial, no factura electrónica DIAN. `AccountStatementReportStoreTest` comprueba carpeta configurable, nombres únicos y conservación de bytes previos.
- El merge normal del PR #30 (`dbf0ba4`) se integró en `feature/commercial-transformation`. Se conservaron las migraciones comerciales V113/V114 y los archivos de coordinación de ambos trabajos. `database/deployment/install.psql` conserva el orden de las 16 entradas originales y añade V113/V114 al final; aplica y registra exactamente 18 versiones. `PostgresStartupVerifier` exige ambas versiones, `customer.legacy_credit_limit`, `beer_product.image_filename` y la ausencia de `customer.credit_limit`, manteniendo la matriz de privilegios mínimos.
- En un clúster PostgreSQL 18.6 efímero y aislado, `database/deployment/install.psql` aplicó las 18 migraciones en `la_exclusiva_test`. Se verificaron una sola fila por versión, el rechazo de una segunda instalación sobre el esquema no vacío, la preservación del cupo histórico de V113, referencias nulas y válidas de imagen y el rechazo SQL de rutas/extensiones no permitidas en V114. `PostgresStartupVerifierIntegrationTest` pasó **3/3** en la ejecución dedicada `-Dlaexclusiva.test.postgres.commercialDeployment=true`.
- La ejecución final `mvn clean verify` con Microsoft JDK 17.0.18, Maven 3.10.0 y PostgreSQL 18.6 temporal conectado únicamente a `127.0.0.1:55432/la_exclusiva_test` terminó **BUILD SUCCESS**: **936 pruebas contabilizadas, 912 aprobadas, 0 fallidas, 0 errores y 24 omitidas**. Surefire confirma **47 pruebas PostgreSQL ejecutadas y aprobadas** en esa ejecución, incluidas la reconstrucción de `ApplicationServices`, login persistente JavaFX de administrador/trabajador, ventas, inventario, compras, clientes, pagos y cartera. El JAR se generó.
- Las 24 omisiones incluyen 21 pruebas PostgreSQL opcionales: 3 de `AccountInstance`, 6 de `ActiveSellerConcurrency`, 11 de `UserSecurityVersion` —estas suites requieren sus barreras específicas sobre el puerto 5432, que no se utilizó— y 1 de esquema incompleto, que exige una base separada con esquema deliberadamente incompleto. Se omitieron además las 3 pruebas de despliegue del verificador en la corrida general; estas sí pasaron 3/3 en la ejecución dedicada de instalación anterior. Ninguna omisión se contó como aprobada.
- Una primera repetición de Maven usó un nombre inicial distinto al exigido por el fixture JavaFX (`qa-pr26-admin`) y falló en una aserción de configuración antes de iniciar la aplicación. Se corrigió solo el parámetro del laboratorio y la repetición final aprobó. El primer intento de invocación Maven también fue separado por PowerShell antes de compilar; se corrigió citando las propiedades `-D`. No se modificó código para ocultar estos fallos de procedimiento.
- Tras la validación final, una consulta de solo lectura confirmó en cero `user_account`, `customer`, `seller`, `beer_product`, `sale`, `sale_payment`, `stock_movement`, `cash_movement`, `supplier` y `purchase_order`; el clúster temporal se detuvo. No se accedió al servicio de PostgreSQL del puerto 5432, a `la_exclusiva` ni a ninguna base compartida o comercial.
- Persisten advertencias no bloqueantes del modelo efectivo OpenJFX y JavaFX cargado desde un módulo sin nombre; también aparecen trazas esperadas de pruebas que simulan fallos. La activación automática de `PostgresStartupVerifier` durante el arranque sigue asignada a Jesús (`feature/jesus-commercial-startup`). No se modificó el PR #30 ni el diseño de Daniel; la revisión visual de las fotos y los contratos FXML sigue pendiente de Daniel.

### Commits correctivos

- `6aa0512` — añade la referencia de imagen a la proyección JDBC de inventario y cubre las tres lecturas.
- `f733cbb` — añade la referencia de imagen al historial JDBC de movimientos y a su regresión PostgreSQL.
- `2515b4f` — compara importes monetarios por valor numérico en la prueba CRUD de clientes.
- `544a5ba` — corrige el fixture y el orden de limpieza acotada de la integración JavaFX/PostgreSQL.
- La actualización de este informe y de la bitácora va en un commit documental separado.

Los nueve commits anteriores y las cuatro correcciones descritas permanecen en el historial publicado. Las consultas JDBC corregidas y la integración V114 deben recibir revisión de Jesús por su contrato de datos compartido. Daniel conserva pendiente integrar visualmente las seis fotos; no se tocó su diseño ni se asignaron imágenes a productos en la base.

### Laboratorio CI del HEAD `cbd54cd` (2026-11-28, Colombia)

- El primer laboratorio del HEAD documental anterior falló antes de iniciar PostgreSQL porque el contenedor temporal no copiaba `.github`; una prueba Java intentó leer `.github/workflows/identity-postgres.yml` dentro del contenedor y recibió `NoSuchFileException`. La preparación ahora copia esa carpeta al volumen aislado y `IdentityValidationPlanTest` protege ese contrato. La prueba dirigida pasó **15/15**.
- En el HEAD `cbd54cd68269b64ff419580f6a128539384da592`, los checks de PR y push de Maven Build y PostgreSQL lab terminaron correctamente. El laboratorio efímero PostgreSQL 18/Java 17 ejecutó **122 pruebas PostgreSQL reales: 122 aprobadas, 0 fallidas, 0 errores, 0 omitidas** (26 + 26 + 66 + 1 + 3 entre sus escenarios de identidad, aplicación, esquema incompleto y despliegue comercial). El escenario comercial comprobó de nuevo el instalador de 18 migraciones, V113/V114 y limpieza de fixtures.
- El check CI Maven ejecutó `xvfb-run -a mvn --batch-mode --no-transfer-progress clean verify` con Temurin 17.0.21: **936 pruebas, 865 aprobadas, 0 fallidas, 0 errores y 71 omitidas**, `BUILD SUCCESS`. Esa ejecución general no configura PostgreSQL; las omisiones no se cuentan como aprobadas y la validación real se informa por separado mediante el laboratorio.
- Los cuatro runs asociados al HEAD (`46208501514`, `46208501521`, `46208494774`, `46208494884`) finalizaron exitosamente. Persisten advertencias no bloqueantes de OpenJFX/módulo sin nombre y el aviso de deprecación Node 20 de `actions/setup-java@v4`. El repositorio no añadió credenciales ni archivos del laboratorio.
- Este fallo fue de preparación del contenedor y no llegó a ejecutar pruebas SQL; se corrigió sin omitir pruebas ni reducir el aislamiento. El arranque del verificador y el trigger sobre `sale.id` continúan pendientes de Jesús; la integración visual de imágenes y FXML sigue pendiente de Daniel.

### Ajustes solicitados en la revisión del PR #31 (2026-11-28)

- El privilegio de escritura para fotos se limita a `UPDATE (image_filename)`; el verificador y el
  smoke de PostgreSQL comprueban el permiso del rol aplicativo y el rechazo de privilegios más
  amplios.
- V114 crea la columna, restricción y comentario en una transacción. Las migraciones anteriores no
  se modificaron.
- La carga de imágenes publica desde un archivo temporal completo en el mismo directorio, sin
  reemplazar archivos existentes. Al leer, se vuelven a verificar tamaño, formato y SHA-256; una
  referencia inválida o archivo alterado produce estado alternativo en la interfaz.
- El botón «Actualizar fotografía» se deshabilita para trabajadores sin `MANAGE_PRODUCTS`; la
  comprobación de permiso del backend se mantiene.
- El mensaje de ubicación del estado de cuenta ocupa el ancho de la ventana y permite envolver la
  ruta larga en resoluciones estrechas sin rehacer el diseño del informe.
- Verificación local JDK 17.0.18/Maven 3.10.0: pruebas dirigidas 45 aprobadas, 3 PostgreSQL omitidas;
  `mvn clean verify`: 940 casos, 869 aprobados, cero fallidos/errores y 71 omitidos. No se utilizó
  ni modificó una base local.
- En los dos eventos CI de este HEAD, Maven Build aprobó 940 casos cada vez (869 aprobados, 0
  fallidos, 0 errores, 71 omitidos). Cada laboratorio aislado de PostgreSQL 18/Java 17 ejecutó
  122/122 pruebas reales, incluidas 3/3 pruebas del smoke comercial con permisos por columna y
  persistencia de la referencia de foto. Los cuatro checks (PR y push) terminaron en éxito. Las
  bases de laboratorio fueron efímeras y se destruyeron; no se usaron bases persistentes.

## PR #33 — Reportes comerciales de solo lectura (2026-11-29)

La rama `feature/commercial-reports`, creada desde `develop` en `8dfe3d3`, agrega un puerto de consulta de reportes, adaptadores en memoria/JDBC y una composición compartida desde `ApplicationServices`. No se agregan tablas, migraciones, pantallas ni escrituras comerciales.

- **Ventas/facturación:** filtra por período, vendedor asociado (`sale.seller_id`) y producto. Agrupa por vendedor y producto; suma `sale_line.unit_price * quantity` con el precio histórico y calcula unidades equivalentes usando `units_per_basket_snapshot`. El conteo usa ventas distintas. La consulta no une pagos, evitando multiplicar importes por el número de líneas/pagos.
- **Recaudos:** agrupa por fecha local de `cash_movement.occurred_at`, incluyendo solo ingresos de pago inicial y abono de ventas (`SALE_INITIAL_PAYMENT`/`SALE_INSTALLMENT` y sus fuentes). No une ventas, líneas ni pagos. Por eso recaudo efectivo permanece separado del valor facturado; pagos de deuda general e ingresos manuales no se presentan como recaudos de ventas.
- **Fechas:** el período recibe fechas inicial y final inclusivas y consulta límites `[inicio, día posterior)`. Las columnas son `TIMESTAMP WITHOUT TIME ZONE`; el contrato interpreta esos límites como hora local `America/Bogota`, sin convertirlos a UTC. El registro de ventas, pagos iniciales y abonos ahora deriva sus `LocalDateTime` del instante del reloj convertido explícitamente a esa zona, sin depender de la zona predeterminada de la JVM. Los registros históricos no se transforman.
- **Autorización:** se usa `CommercialReportingService` con la autoridad de sesiones de la composición. El trabajador queda restringido al `seller_id` de su identidad vigente y no puede consultar recaudos de caja con sus permisos actuales; la consulta de recaudos exige `VIEW_CASH`. La integración visual queda fuera de este PR.
- **Semántica histórica:** el esquema actual no contiene estado de anulación, reversión de venta ni flujo de devoluciones. Se incluyen las ventas persistidas con líneas; no se inventa un descuento de devoluciones ni se infiere que ajustes manuales de inventario/caja reviertan una venta. Los nombres de vendedor/producto reflejan etiquetas actuales, no snapshots históricos; IDs y precios de línea son los datos estables disponibles.
- **Límite financiero:** no se calcula costo ni utilidad. Las compras existentes no proporcionan al reporte un costo histórico confiable por unidad vendida/lote. Tampoco se atribuyen los movimientos manuales o deuda general a ventas.
- **Validación local:** Microsoft JDK 17.0.18, Maven 3.10.0. Suite dirigida: 29 pruebas contabilizadas, 28 aprobadas, 0 fallidas, 0 errores y 1 PostgreSQL omitida por no habilitar el laboratorio. `mvn clean verify`: BUILD SUCCESS, 947 pruebas, 875 aprobadas, 0 fallidas, 0 errores y 72 omitidas. Las omisiones son optativas y requieren laboratorio PostgreSQL; no se cuentan como aprobadas.
- **PostgreSQL:** `CommercialReportQueryJdbcPostgresIntegrationTest` corre en el laboratorio efímero de CI, con fixtures identificados al azar, teléfono compatible con V110 y limpieza solo por IDs/claves propios. Comprueba filtros, límites de período, ausencia de multiplicación entre líneas/pagos, facturación `$590.00`, recaudos `$450.00`, período vacío y alcance/denegaciones de trabajador. El laboratorio usa PostgreSQL 18 y Java 17 con imágenes por digest; no ejecuta migraciones nuevas ni accede a bases locales/comerciales. En el HEAD `78e0066`, el laboratorio ejecutó **120 pruebas PostgreSQL reales: 120 aprobadas, 0 fallidas, 0 errores y 0 omitidas** (26 + 26 + 67 + 1); la integración de reportes pasó 1/1. Esta evidencia es del CI; localmente la prueba quedó omitida.
- **Cambios coordinados:** no se editaron migraciones, FXML, controladores visuales ni contratos de navegación. Jesús no requiere cambios a `sale.id` ni al arranque. Daniel puede integrar posteriormente el servicio/contrato de reportes en una pantalla sin cambiar filtros, semántica ni controles existentes.
- **Commits:** `a5fbeb3` (puerto, modelos, servicio autorizado y adaptadores; pruebas unitarias), `3d6d485` (integración PostgreSQL al laboratorio efímero y regresión del plan CI), `8032def` (documentación comercial) y `78e0066` (teléfono numérico y aserción previa de unicidad del fixture). Los checks PR del HEAD `78e0066` finalizaron con Maven Build y laboratorio PostgreSQL exitosos; PR #33 sigue abierto, sin fusionar.

### Sincronización con PR #34 de Daniel (2026-11-29)

- Se integró `origin/develop` mediante merge normal en `feature/commercial-reports`, sin conflictos. El merge `bd201070173b219d85157cd059a2e38552cdc74d` incorpora el PR #34 (`a9f9ff3a7b75af636a8f83cab8f9295bf5098be8`) y conserva los commits de reportes.
- La revisión de compatibilidad confirmó que `CommercialReportingService` conserva sus controles de `VIEW_SELLERS`/alcance del vendedor vigente y `VIEW_CASH`; `ApplicationServices` mantiene la composición de reportes. Los nuevos componentes `ProductPhotoSupport`, las actualizaciones de `InventoryController`/`SalesController` y los FXML/CSS de Daniel quedaron integrados junto con sus regresiones, sin cambios funcionales adicionales a reportes.
- En el HEAD del merge, `git diff --check origin/develop...HEAD` pasó. Microsoft JDK 17.0.18 y Maven 3.10.0: `mvn clean verify` terminó `BUILD SUCCESS`, **962 pruebas contabilizadas: 890 aprobadas, 0 fallidas, 0 errores y 72 omitidas**. La omisión local de pruebas optativas PostgreSQL no se cuenta como aprobación. `ProductPhotoPresentationTest` aprobó 15/15.
- La evidencia PostgreSQL proviene del laboratorio efímero CI del mismo HEAD: **120/120 pruebas PostgreSQL reales aprobadas**, cero fallos, errores u omisiones; `CommercialReportQueryJdbcPostgresIntegrationTest` aprobó 1/1. Se usaron PostgreSQL 18/Java 17 en el entorno aislado de Actions; no se tocó ninguna base local, compartida o comercial.
- Los cuatro checks de PR y push (Maven y PostgreSQL) del merge HEAD `bd20107` finalizaron exitosamente. La corrida Maven general de CI separa las pruebas optativas omitidas de la suite PostgreSQL dedicada. Persisten advertencias no bloqueantes de OpenJFX/módulo sin nombre, APIs de prueba deprecadas y operaciones no seguras de tipos en pruebas.
- No se modificó código de producción para esta sincronización; la integración funcional corresponde al trabajo ya fusionado de Daniel. El PR #33 continúa abierto y sin fusionar. En el HEAD documental `0f1b80a`, los cuatro checks PR/push de Maven y PostgreSQL terminaron en éxito; el laboratorio efímero se completó.

### Equivalencia en la clasificación de recaudos (2026-11-29)

Los dos adaptadores de `CommercialReportQuery` consideran recaudo de venta únicamente el ingreso cuya categoría y origen coinciden: `SALE_INITIAL_PAYMENT` con `SALE_INITIAL`, o `SALE_INSTALLMENT` con `SALE_INSTALLMENT`. El adaptador en memoria aplica el mismo filtro que PostgreSQL. La restricción `ck_cash_movement_classification` de V102 impide persistir pares incompatibles; el filtro en memoria conserva la equivalencia del puerto ante movimientos mal formados entregados por una dependencia simulada o defectuosa.

- **Validación de la equivalencia:** regresión local 2/2; `mvn clean verify` con Java 17 pasó con 963 pruebas, 891 aprobadas, 0 fallidas, 0 errores y 72 omitidas localmente. En el commit de código `8bb6902`, Maven y el laboratorio PostgreSQL fueron exitosos en eventos PR y push; la evidencia del laboratorio es efímera y no usa bases locales/comerciales.

### Observaciones de revisión y sincronización del PR #33 (2026-11-29)

- Se integró `origin/develop` con merge normal `2d60fed9f6f15b2d3ef0902cbb76ce0a5ae6740d`, que contiene el merge de Daniel `45b1861220245abeaf848b1541a26b28cebdf1d3` (PR #35). No hubo conflictos; el historial de reportes y el trabajo visual de Daniel se conservaron. La rama quedó 0 commits detrás de `origin/develop`.
- `BusinessTime` fija `America/Bogota` y acepta un `Clock` inyectable. `SaleService`, `JdbcSalesWorkflow` y `SaleRepositoryJdbc` usan ese reloj para venta, pago inicial y abonos; los movimientos de caja vinculados reutilizan la fecha persistida del pago. La regresión ejecuta la JVM en UTC con reloj controlado a ambos lados de medianoche y verifica el día de Bogotá para venta, pago inicial y abono.
- `units_sold` castea cantidad y capacidad de presentación a `BIGINT` antes de multiplicar. La regresión del laboratorio PostgreSQL agrega una venta ficticia de 100.000.000 canastas de 24 unidades y espera el total 2.400.000.003, superior al rango de `INTEGER`; la prueba no accede al flujo normal de inventario ni altera sus límites.
- El adaptador en memoria agrupa solo por IDs estables de vendedor/producto y obtiene nombres vigentes desde sus repositorios; si la entidad ya no existe, usa una etiqueta de respaldo derivada de las ventas históricas. La prueba cubre ventas antes/después del cambio de nombre y espera una única fila por identidad.
- La regresión JavaFX heredada de Daniel tardaba 26,5 s al verificar reiteradamente fotos e integridad bajo la suite; su espera de test era de 5 s (y el contenedor externo de 30 s). Se ampliaron únicamente esos límites de sincronización a 20/120 s, sin quitar escenarios ni aserciones.
- En Microsoft JDK 17.0.18 y Maven 3.10.0, la suite dirigida quedó 39/39 aprobada y `mvn clean verify` quedó `BUILD SUCCESS`: **974 pruebas, 902 aprobadas, 0 fallidas, 0 errores y 72 omitidas**. `ProductPhotoPresentationTest` aprobó 15/15. Las integraciones PostgreSQL se omitieron localmente por no habilitar el laboratorio; el test de desbordamiento SQL queda pendiente de evidencia del laboratorio efímero de CI y no se cuenta como aprobado todavía.
- Persisten avisos no bloqueantes de modelo efectivo OpenJFX, carga JavaFX desde módulo sin nombre, APIs deprecadas y operaciones de tipos no verificadas en tests. No se configuró ni usó base PostgreSQL local, compartida o comercial.
- Commits funcionales publicados: `d655742` (fechas comerciales en Bogotá), `5632f9f` (multiplicación SQL segura en `BIGINT`), `c94f684` (agrupación por identidades estables y etiquetas vigentes) y `af3bf5f` (margen de espera para la regresión visual de fotos).
- Checks del HEAD `af3bf5f231ffaabd405f9c0c8e8671a6796457cc`: Maven Build y laboratorio PostgreSQL efímero de GitHub Actions finalizaron exitosamente (runs PR `46293891083` y `46293891014`). Maven CI usó Java 17 + Xvfb y reportó 974 pruebas: 902 aprobadas, 0 fallidas, 0 errores y 72 omitidas. El laboratorio PostgreSQL 18/Java 17 ejecutó 120 pruebas reales (26 + 26 + 67 + 1), todas aprobadas, sin omisiones; el conjunto de aplicación incluye `CommercialReportQueryJdbcPostgresIntegrationTest`, cuya regresión de multiplicación grande quedó bajo el parámetro de laboratorio habilitado. El laboratorio registró recuperación, limpieza acotada y destrucción de su instancia efímera.
