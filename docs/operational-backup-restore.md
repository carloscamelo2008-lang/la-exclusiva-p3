# Respaldo y recuperación operativa

Esta guía cubre PostgreSQL hasta V118 (22 migraciones comerciales), las fotografías locales de productos y los reportes PDF. El paquete contiene datos comerciales y puede contener estados de cuenta; trátalo como información confidencial.

## Antes de crear un respaldo

- Confirma el servidor local, el puerto, el nombre exacto de la base y el usuario de respaldo. La herramienta acepta solo `localhost` o `127.0.0.1` y vuelve a comprobar el destino desde PostgreSQL.
- Cierra La Exclusiva y acuerda una ventana estable para detener las escrituras. El parámetro `-MaintenanceWindowConfirmed` registra esa confirmación; no cierra la aplicación por ti.
- Comprueba que estén instalados `psql`, `pg_dump` y `pg_restore` de la misma versión mayor que el servidor.
- Asegura que el archivo privado de contraseñas de PostgreSQL (`PGPASSFILE` o la ubicación protegida del usuario) tenga permisos restringidos. Las herramientas usan autenticación sin solicitar ni imprimir la contraseña. No pongas la contraseña en argumentos, historial, manifiestos ni documentos.
- Verifica que existan y sean legibles las carpetas configuradas. Por omisión son `%USERPROFILE%\La Exclusiva\Productos` y `%USERPROFILE%\La Exclusiva\Reportes`. Puedes cambiarlas con `LAEXCLUSIVA_PRODUCT_IMAGES_DIR` y `LAEXCLUSIVA_REPORTS_DIR`.

## Crear y verificar

Primero revisa qué haría el comando. `-WhatIf` no consulta PostgreSQL ni crea carpetas:

```powershell
$dbName = 'la_exclusiva'
& .\scripts\backup\New-LaExclusivaBackup.ps1 `
  -WhatIf `
  -DatabaseName $dbName `
  -ConfirmDatabaseName $dbName `
  -DatabaseUser $env:LAEXCLUSIVA_DB_USER `
  -MaintenanceWindowConfirmed
```

Después de comprobar que La Exclusiva está cerrada, ejecuta el mismo comando sin `-WhatIf`:

```powershell
& .\scripts\backup\New-LaExclusivaBackup.ps1 `
  -DatabaseName $dbName `
  -ConfirmDatabaseName $dbName `
  -DatabaseUser $env:LAEXCLUSIVA_DB_USER `
  -HostName localhost `
  -Port 5432 `
  -MaintenanceWindowConfirmed
```

El directorio predeterminado de salida es `%USERPROFILE%\La Exclusiva\Respaldos`. También puedes indicar `-DestinationRoot` fuera del repositorio. Cada ejecución crea un directorio nuevo con `database.dump` (`pg_dump -Fc`), `product-images/`, `reports/` y `manifest.json`. El manifiesto registra SHA-256, tamaño, rutas relativas, versiones de herramientas, servidor, esquema, conteos y huellas de contenido de las tablas. No almacena contraseñas. Un fallo elimina el directorio parcial y no anuncia un respaldo válido.

Comprueba el paquete sin conectarte a PostgreSQL:

```powershell
& .\scripts\backup\Test-LaExclusivaBackup.ps1 -BackupPath 'D:\Respaldos\backup-...'
```

El verificador valida el JSON, las rutas, los archivos esperados y sus hashes, y ejecuta `pg_restore --list`. Sus códigos de salida son `0` válido, `2` incompleto, `3` corrupto, `4` error de configuración y `5` verificación no ejecutada. Solo `VALIDO` indica que todas las comprobaciones requeridas terminaron bien.

## Conservar el paquete

Guarda al menos una copia en almacenamiento cifrado, con acceso limitado al personal autorizado, y otra copia independiente del computador de caja. No guardes paquetes, manifiestos de producción ni evidencias con datos en Git, correo sin protección o carpetas compartidas abiertas. Conserva también el instalador de la versión desplegada y la información para recuperar por separado las credenciales y los roles; el volcado de una base no incluye las definiciones de roles del clúster.

SHA-256 detecta daños accidentales cuando el manifiesto sigue protegido. El manifiesto no está firmado: quien pueda reemplazar tanto los archivos como el manifiesto puede fabricar una copia internamente consistente. Protege el paquete y, si necesitas prueba de autenticidad, conserva por separado la huella del manifiesto en un medio controlado.

## Ensayar una restauración

Antes de iniciar o montar archivos, el laboratorio consulta el contexto activo con `docker context show` y obtiene su endpoint con `docker context inspect`. Sigue la precedencia del CLI: `DOCKER_CONTEXT` prevalece sobre `DOCKER_HOST`; sin esas variables usa el endpoint del contexto activo. Acepta únicamente el socket Unix estándar de Linux (`/var/run/docker.sock` o `/run/docker.sock`), el socket rootless de `/run/user/<uid>/docker.sock`, el socket Docker Desktop para Linux bajo `$HOME/.docker/desktop/docker.sock` y los named pipes locales reconocidos de Docker Desktop para Windows: `npipe:////./pipe/docker_engine` y `npipe:////./pipe/dockerDesktopLinuxEngine` (este último corresponde al contexto `desktop-linux`). Rechaza TCP, SSH, named pipes arbitrarios y endpoints desconocidos, aunque el contexto se llame `default`. Tras la comprobación, cada comando dirigido al motor usa `docker --host <endpoint>` y limpia temporalmente `DOCKER_HOST`, `DOCKER_CONTEXT`, `DOCKER_TLS_VERIFY` y `DOCKER_CERT_PATH`, incluida la limpieza final; un cambio posterior del contexto no redirige el laboratorio.

El laboratorio crea un clúster y una base nuevos en Docker con la imagen PostgreSQL fijada por digest. No publica puertos, usa `--network none`, monta el paquete validado en solo lectura, copia únicamente el volcado a un `tmpfs`, no ejecuta `pg_restore --clean` ni `--create` y no modifica bases preexistentes. Requiere que Docker esté disponible y que la imagen fijada ya esté descargada; el script no la obtiene automáticamente. Prepara la imagen de antemano en el mismo motor local validado; CI inspecciona el contexto y fija el endpoint antes de descargarla:

```powershell
& .\scripts\backup\Restore-LaExclusivaBackupLab.ps1 `
  -BackupPath 'D:\Respaldos\backup-...'
```

La restauración usa `--no-owner --no-privileges --exit-on-error --single-transaction`, comprueba el registro de V118, compara conteos y huellas de las filas, valida las referencias y bytes de fotografías y comprueba los hashes de los PDF copiados al área temporal. El límite temporal para los datos PostgreSQL es 4 GiB por omisión; puedes ajustarlo con `-LabStorageGiB` entre 1 y 64 según el espacio que requiera la copia restaurada y la memoria disponible para Docker. El archivo comprimido recibe un área temporal calculada a partir de su tamaño, con un máximo de 64 GiB. Si se agota el espacio, el ensayo falla y no toca bases preexistentes. Registra un JSON de evidencia junto al paquete y elimina el clúster y los archivos temporales que creó. Conserva esa evidencia fuera del repositorio. `NO_EJECUTADA` significa que el paquete no fue restaurado; nunca lo cuentes como éxito. `FALLIDA` requiere investigar y repetir el ensayo después de corregir la causa.

Las huellas de datos usan conteo, XOR y suma de `hashtextextended` por fila para comparar contenido con coste de memoria acotado. Sirven para detectar cambios accidentales durante el respaldo o restauración; no son una firma criptográfica ni sustituyen la protección del manifiesto.

## Ensayo incremental de V117 a V118

Ejecuta este procedimiento exclusivamente sobre una copia aislada con datos ficticios. Conserva un respaldo V117 y registra sus conteos y huellas antes de ensayar. El instalador completo está reservado a un esquema `public` vacío.

1. Restaura la copia V117 en un clúster dedicado. Confirma servidor, base y rol instalador; comprueba que V117 esté registrado y V118 ausente.
2. Con la aplicación detenida, aplica únicamente [V118](../database/migrations/V118__supplier_obligations_and_payments.sql) con `psql -X -v ON_ERROR_STOP=1`.
3. Comprueba las tablas `supplier_obligation` y `supplier_obligation_payment`, sus claves, límites de saldo, huellas, medios de pago y referencia obligatoria a `cash_movement`. Verifica que la clasificación de Caja admita el egreso de abono proveedor para ese origen y que no se hayan creado obligaciones o pagos ficticios.
4. Registra V118 una vez en `schema_migration`, aplica los privilegios mínimos de `database/README.md`, y compara conteos y huellas existentes con el respaldo inicial. Ejecuta el verificador de arranque, el recorrido de obligaciones y pagos en la base aislada y un ensayo de respaldo/restauración V118. No vuelvas a ejecutar el DDL si se confirmó; inspecciona el estado antes de reparar un registro de versión incompleto.

Los importes deben confirmarse con el negocio; no se asignan a partir de pedidos o recepciones. V118 no define vencimientos ni intereses.

## Ensayo incremental de V116 a V117 (histórico)

Este procedimiento se conserva como evidencia histórica y no prepara un paquete válido para el verificador actual, que exige V118. Para el esquema vigente, sigue el ensayo incremental de V117 a V118 anterior. Si necesitas reproducir esta transición histórica, hazlo solo en una copia aislada con herramientas de respaldo V117 y registra conteos y huellas antes de empezar.

1. Restaura la copia en un clúster dedicado y confirma el servidor, la base de ensayo y el rol instalador. Comprueba que `public.schema_migration` registra las 20 versiones hasta V116, que V117 está ausente y que `public.sale.registered_by_user_id` aún no existe.
2. Con la aplicación detenida en el entorno de ensayo, ejecuta con `psql -X` y `ON_ERROR_STOP=1` únicamente [V117](../database/migrations/V117__sale_registered_by_user_id.sql). El instalador completo está reservado para esquemas vacíos.
3. Comprueba que la columna sea `BIGINT` nullable, que la FK apunte a `public.user_account(id)` con `ON DELETE RESTRICT`, que los actores históricos sigan en `NULL` y que los conteos y valores anteriores coincidan con la copia inicial. Tras esas comprobaciones, registra una sola fila en `public.schema_migration` con `version = 'V117'` y `script_name = 'V117__sale_registered_by_user_id.sql'`. Si el DDL queda confirmado y falta el registro, detén el ensayo y verifica el estado antes de registrar la versión o partir de otra copia. Evita volver a ejecutar el DDL.
4. Confirma las 21 versiones, ejecuta el verificador de arranque y ensaya respaldo y restauración de la copia V117. Conserva la evidencia fuera del repositorio. Cualquier intervención posterior en un entorno comercial requiere su propio procedimiento aprobado.

## Si se pierde el computador

1. Aísla el equipo y comunica la pérdida según el procedimiento de seguridad del negocio.
2. Recupera una copia protegida del paquete, la versión de la aplicación y el instalador. Confirma la huella del manifiesto si se conservó por separado.
3. Verifica el paquete y ensaya su restauración en el laboratorio antes de preparar el nuevo equipo.
4. Reinstala y configura Java 17, PostgreSQL, roles y carpetas con ayuda del administrador responsable. Recupera las credenciales desde su almacén privado; no las copies del paquete ni las incluyas en tickets.
5. La restauración en la base comercial y cualquier migración requieren un plan, autorización expresa, ventana de mantenimiento, respaldo verificado y revisión del destino por el responsable de PostgreSQL. Los scripts de esta fase solo restauran en el laboratorio temporal y no aplican migraciones automáticamente.

## Comprobar preparación del equipo

La revisión predeterminada no abre una conexión ni cambia el entorno:

```powershell
& .\scripts\backup\Test-LaExclusivaOperationalReadiness.ps1
```

Presenta como comprobados, incumplidos o pendientes Java 17, PowerShell, utilidades PostgreSQL, variables de conexión sin revelar secretos, carpetas y ACL, disponibilidad de un paquete verificable y autorización previa a migraciones. La lectura de esquema es opcional y requiere confirmar el nombre exacto:

```powershell
& .\scripts\backup\Test-LaExclusivaOperationalReadiness.ps1 `
  -InspectDatabase `
  -ConfirmDatabaseName 'la_exclusiva'
```

La lectura solo consulta `schema_migration`; no instala ni cambia versiones. La herramienta no evalúa por sí sola todos los permisos efectivos de Windows; los presenta como pendientes de revisión manual.

## Evidencia y límites de esta fase

Los resultados de la auditoría original documentados a continuación corresponden a V116 y se conservan como evidencia histórica. La referencia operativa vigente es V118.

La fase comenzó desde `origin/develop` en `fff15de1f2365dac0c33c732fee55c1418158031`. Históricamente, durante esa implementación, el PR #41 de Jesús se integró y `develop` avanzó a `f96c0ec4ab8f20130b34581fab7bdbbab21d5fdd`; entonces se rebasó la rama para conservar V116 y las contribuciones integradas. En la auditoría correctiva, `git fetch origin` confirmó que `origin/develop`, la base del PR #42 y su merge-base estaban en `f96c0ec4ab8f20130b34581fab7bdbbab21d5fdd`, así que no hizo falta merge ni rebase. El PR #42 seguía abierto y sin integrar. Esta corrección actualiza de forma acotada los conteos vigentes en `database/README.md` y `database/migrations/README.md`, que también habían sido editados por el PR #41 ya integrado; no cambia las migraciones ni el código aportado por Jesús. Tampoco altera las reglas de ventas, abonos, caja, cartera ni obligaciones. El área original de `feature/commercial-reports` se dejó intacta.

En la auditoría correctiva se detectaron Windows PowerShell 5.1, PowerShell 7.6.9 y Git 2.45.1. La regresión pasó en ambos PowerShell: 38 aprobadas y 0 fallidas en cada versión. El equipo tiene Oracle Java 26, pero no Java 17, Maven, Docker ni `psql`/`pg_dump`/`pg_restore`; el laboratorio PostgreSQL local terminó `NO_EJECUTADA` (código 3) por falta de Docker y no se usó una instancia PostgreSQL existente. GitHub Actions validó el endpoint local antes de ejecutar comandos Docker, aprobó las 38 regresiones y restauró datos ficticios en PostgreSQL 18 hasta V116, verificando huellas de tablas, referencias, valores comerciales y limpieza del contenedor y archivos temporales. `mvn clean verify` terminó correctamente: 1.051 pruebas, 0 fallidas, 0 errores y 82 omitidas por requerir infraestructura externa; las omitidas no se cuentan como aprobadas. El laboratorio PostgreSQL de identidad y compras quedó omitido por sus condiciones de activación. No se conectó ninguna base comercial.

### Regresión de `ValidatedDockerEngine` y evidencia actual

La revisión adicional agrega tres casos que inyectan directamente en `Invoke-LaExclusivaRestoreLab -ValidatedDockerEngine` endpoints TCP, SSH y un named pipe no permitido. Los tres se rechazan antes de cualquier llamada Docker, devuelven y guardan evidencia `NO_EJECUTADA`, y no declaran comprobaciones de restauración aprobadas. Un caso positivo pasa un motor local resuelto previamente y comprueba que `info`, `image inspect`, `run`, `exec` y `stop` conservan el mismo endpoint durante la restauración y limpieza. Las suites completas aprobaron **45 pruebas, 0 fallidas** tanto en Windows PowerShell 5.1 como en PowerShell 7. GitHub Actions también aprobó las 45 regresiones y el laboratorio aislado real con PostgreSQL 18 en Ubuntu. `mvn clean verify` terminó con **1.051 pruebas, 0 fallidas, 0 errores y 82 omitidas** (`BUILD SUCCESS`). El laboratorio de identidad/compras fue omitido por su condición de rama.

### Prueba operativa de Docker Desktop en Windows pendiente

Las regresiones que ejercitan `desktop-linux` y el named pipe `npipe:////./pipe/dockerDesktopLinuxEngine` usan el runner Docker simulado; verifican la selección del endpoint, las llamadas y los rechazos, pero no se conectan a un named pipe real. En el entorno de esta revisión no está disponible Docker Desktop ni el motor Docker en Windows. Por tanto, la validación operativa con ambos named pipes en Docker Desktop real queda **pendiente** y debe ejecutarse en un equipo Windows con Docker Desktop activo. Las pruebas Docker/PostgreSQL de GitHub Actions se ejecutan en Ubuntu y no sustituyen esa validación de Windows.
