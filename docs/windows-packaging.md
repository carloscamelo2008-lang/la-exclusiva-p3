# Empaquetado de escritorio para Windows

Esta guía construye una distribución Windows x64 de **La Exclusiva** con Java 17,
JavaFX y sus bibliotecas nativas de Windows. `jpackage` incorpora una imagen de
runtime Java, por lo que el equipo de destino no necesita instalar Java, Maven
ni un IDE. El proceso produce primero un `app-image` y, cuando se solicita, un
instalador MSI con acceso directo de escritorio y entrada en el menú Inicio.

## Requisitos de construcción

- Windows 10/11 x64.
- JDK 17 x64 con `javac`, `jar` y `jpackage`; Java 17 se fija en el script.
- Maven 3.8 o posterior.
- Conexión a Maven Central para dependencias todavía no almacenadas en caché.
- Para MSI, WiX Toolset 3.14.1. El script acepta `-WixBin`; si no se indica,
  descarga el ZIP portable oficial fuera del repositorio, fija la versión y
  comprueba su SHA-256 antes de extraerlo. WiX se guarda en `%LOCALAPPDATA%` y
  no se instala globalmente ni se incluye en el producto.

`jpackage` crea paquetes nativos en el sistema operativo de destino; el MSI se
debe generar en Windows. JavaFX se resuelve con clasificadores `win` mediante
Maven, por lo que el producto no reutiliza bibliotecas nativas de Linux o macOS.

## Construir

Desde PowerShell en la raíz del repositorio:

```powershell
$env:JAVA_HOME = 'C:\ruta\al\jdk-17'
.\scripts\package-windows.ps1 -Target app-image
.\scripts\package-windows.ps1 -Target all
```

Si Maven no está en `PATH`:

```powershell
.\scripts\package-windows.ps1 -Target all `
  -Maven 'C:\ruta\a\apache-maven\bin\mvn.cmd' `
  -JavaHome $env:JAVA_HOME
```

Los resultados quedan bajo `dist\windows-package\<id-de-build>\`. Cada
ejecución usa una carpeta nueva y no sobrescribe distribuciones anteriores.
`validation-summary.txt` registra versiones, recuento de Surefire y rutas de
artefactos, nunca valores de variables de entorno.

El script ejecuta `mvn clean verify`, copia solo dependencias del alcance
`runtime`, comprueba las bibliotecas PostgreSQL JDBC, PDFBox, Angus Mail y las
cuatro bibliotecas JavaFX con clasificador `win`, y compila una entrada gráfica
dedicada. El JAR de distribución excluye `Main` y `DemoDataInitializer`; el
launcher rechaza `--demo`. El paquete conserva el arranque comercial: requiere
PostgreSQL local y el esquema vigente hasta V118, y no usa memoria como respaldo.
El script retira variables JDBC y SMTP durante `mvn clean verify`.
El smoke sin una base valida la pantalla de bloqueo seguro; con
`-SmokeWithIsolatedPostgres` valida que una base de laboratorio exacta
`la_exclusiva_packaging_test` llegue al primer administrador o al login. Esta
opción requiere que la base esté creada y migrada con antelación.

El resultado `app-image` incluye `La Exclusiva.exe` y la imagen recortada de
runtime Java (`runtime\lib\modules` y la JVM nativa). El smoke launch abre la
ventana y comprueba el título de arranque esperado antes de cerrarla. El modo
aislado confirma la conexión y la verificación del esquema hasta que aparezca
el asistente del primer administrador o el login; no crea cuentas, productos ni
movimientos. No sustituye el recorrido manual de todos los módulos.

## Marca

El logo original aprobado y el icono ICO siguen pendientes. No se reconstruye
el logo ni se modifica la mascota. La ruta reservada para el ICO oficial es:

```text
src/main/resources/com/laexclusiva/ui/images/brand/icons/la-exclusiva.ico
```

También se puede pasar un archivo aprobado con `-IconPath`. Sin ese recurso,
`jpackage` genera un artefacto de prueba con icono genérico. Esa variante no es
la identidad visual final. La mascota se empaqueta sin transformación desde el
recurso original documentado en `src/main/resources/com/laexclusiva/ui/images/mascot/README.md`.

## Configuración segura de operación

La distribución no contiene usuarios, contraseñas, URL de bases, tokens ni
secretos SMTP. No se carga catálogo o información comercial de demostración y
no se aplica ninguna migración al iniciar.

### Arranque comercial y primer administrador

El arranque comercial usa PostgreSQL. En una base preparada hasta V118, sin
cuentas existentes, la aplicación abre el asistente gráfico del primer
administrador y valida su contraseña antes de guardar la cuenta. No necesitas
sembrar una cuenta ni incluir una contraseña en el paquete. El modo `memory`
queda reservado a pruebas o recorridos sin persistencia y pierde sus datos al
cerrar; no se usa para operar el negocio. Las variables
`LAEXCLUSIVA_INITIAL_ADMIN_USERNAME` y `LAEXCLUSIVA_INITIAL_ADMIN_PASSWORD`
pertenecen al bootstrap de composiciones controladas y no reemplazan el
asistente comercial.

### Operación persistente con PostgreSQL

Configure explícitamente, en el entorno protegido del usuario que ejecuta la
aplicación:

```text
LAEXCLUSIVA_PERSISTENCE_MODE=postgres
LAEXCLUSIVA_DB_URL=jdbc:postgresql://127.0.0.1:5432/la_exclusiva
LAEXCLUSIVA_DB_USER=<usuario de aplicación>
LAEXCLUSIVA_DB_PASSWORD=<secreto administrado fuera del repositorio>
```

Prepare previamente el esquema hasta V118 siguiendo `database/README.md` y el
contrato de integración JDBC. El destino comercial debe ser PostgreSQL local
(`localhost` o `127.0.0.1`); el arranque no ejecuta migraciones ni cambia a memoria ante
errores de conexión, permisos o esquema incompleto. Configure el primer
administrador desde la pantalla inicial si la base no tiene usuarios. Proteja
las credenciales de PostgreSQL con el mecanismo local aprobado por TI y no las
escriba en scripts, accesos directos compartidos, archivos del proyecto o logs.

El envío SMTP real permanece desactivado. Esta guía no habilita ni configura
SMTP. No conecte la verificación de empaquetado a bases locales, compartidas o
productivas.

## Instalación, comprobación y desinstalación

El instalador es MSI por usuario e incorpora accesos directos al escritorio y
al menú Inicio. La versión de prueba sin firma puede producir advertencias de
Windows SmartScreen; el instalador no está firmado ni es una versión de
distribución final. El desinstalador elimina el programa instalado. No se
ejecuta código de limpieza de bases ni se borran directorios de datos del
usuario. PostgreSQL conserva la información comercial; las fotografías y los
PDF se conservan en las carpetas locales y deben incluirse en los respaldos.

Lista manual para validar en Windows antes de entregar a usuarios:

1. Instalar el MSI por usuario y abrir «La Exclusiva» desde Inicio y el acceso
   directo del escritorio.
2. Iniciar sesión con cuentas ficticias de administrador y trabajador; revisar
   dashboard, Inventario, Ventas, Compras/Recepción, Cartera, Alertas y PDF.
3. Cerrar sesión, cerrar la aplicación y volver a abrirla. Confirmar la pérdida
   de datos solo en modo memoria y la persistencia solo en una PostgreSQL de
   pruebas configurada de forma explícita.
4. Probar PostgreSQL no configurado o inválido y confirmar que el arranque falla
   cerrado, sin sesión alternativa en memoria.
5. Desinstalar desde Configuración de Windows y confirmar que no se eliminan
   datos PostgreSQL ni archivos del usuario.
6. Repetir la inspección con el logo e ICO oficiales cuando sean aprobados.

Estas pruebas manuales no se consideran aprobadas hasta ejecutarlas en cada
equipo de destino. El smoke launch y `mvn clean verify` son validaciones
automatizadas separadas.

## Evidencia de la candidata final — 2 de diciembre de 2026

Se generaron el app-image y el MSI en Windows x64 con JDK 17.0.18 y Maven
3.9.16. El MSI se encuentra en
`dist/windows-package/20261202-094547-e7bb4e6e/installer/La Exclusiva-1.0.0.msi`;
su SHA-256 es
`dfdc2ac61a98cffe9aa90274220366ff2c563791797da90d92ca48e0945ef647`.
El resumen de pruebas está en
`dist/windows-package/20261202-094547-e7bb4e6e/validation-summary.txt` y la
comprobación de instalación en `installation-verification.txt` dentro de esa
misma carpeta.

El smoke del app-image llegó al asistente del primer administrador usando la
base sintética `la_exclusiva_packaging_test`. El MSI se instaló y desinstaló
por usuario con código 0; el ejecutable instalado mostró el mismo asistente y,
al retirar la configuración PostgreSQL, la ventana de arranque bloqueado con
**Reintentar**/**Salir**. No se creó una cuenta ni se introdujo una contraseña.
Después de desinstalar, la base sintética siguió en V118. `mvn clean verify`
para empaquetar contó 1.124 pruebas: 1.036 aprobadas, 0 fallidas, 0 errores y
88 omitidas porque el empaquetador retira variables JDBC/SMTP durante esa
pasada. El ensayo PostgreSQL completo se documenta por separado en
`docs/entrega/pruebas-y-limitaciones.md`.

El MSI conserva icono genérico y no está firmado; esta prueba confirma la
instalación en el equipo de construcción, no en el computador del negocio.

## Evidencia histórica de PR #28 — 23 de noviembre de 2026

Los datos siguientes pertenecen a una revisión anterior de
`feature/windows-installer`, no al código actual de `develop` ni al artefacto
generado para esta entrega. Se conservan como antecedente y no se usan para
afirmar aceptación del HEAD actual.

En el equipo Windows que reportó `Windows 10 Home Single Language`, build
26200, se construyó con Microsoft JDK 17.0.18, Maven 3.10.0 y WiX Toolset
3.14.1. El script verificó el SHA-256 del ZIP portable de WiX antes de
extraerlo. La ejecución final terminó correctamente y creó:

- `dist/windows-package/20261123-232207-cbe28453/app-image/La Exclusiva/`:
  imagen de aplicación con 371 archivos (151.681.491 bytes), launcher
  `La Exclusiva.exe` y runtime Java incluido.
- `dist/windows-package/20261123-232207-cbe28453/installer/La Exclusiva-1.0.0.msi`:
  65.066.402 bytes, SHA-256
  `A9899F091AEB947F39B1A0DB5E14D0AA99CD208378418C0177435684E4904069`.

La inspección de la imagen confirmó el runtime Java, los JAR con clasificadores
JavaFX `win`, PostgreSQL JDBC y PDFBox. No se incluyeron `Main` ni
`DemoDataInitializer` en el JAR de escritorio. `mvn clean verify` contabilizó
879 pruebas: 817 aprobadas, 0 fallidas, 0 errores y 62 omitidas, todas las
integraciones PostgreSQL optativas al retirar deliberadamente las variables de
conexión. El smoke launch mantuvo JavaFX activo durante 12 segundos. No se
conectó a PostgreSQL ni SMTP durante la construcción.

También se instaló el MSI por usuario, se abrió la aplicación desde el acceso
directo del menú Inicio, y se comprobaron el login de una cuenta administradora
ficticia, el dashboard y la navegación visible de Inventario, Ventas,
Compras/Recepción, Cartera, Alertas y Caja. Se creó en memoria un vendedor y una
cuenta trabajadora ficticios; el login de trabajador funcionó, su dashboard
mostró ese rol, y los accesos de administración/caja no aparecieron. Se
comprobó que los controles de escritura de Compras estaban deshabilitados y que
el vendedor asignado del trabajador no era editable. Tras cerrar sesión,
cerrar y volver a abrir la aplicación, se pudo iniciar sesión otra vez con el
administrador temporal porque el bootstrap de memoria se ejecutó de nuevo; los
registros de memoria no constituyen persistencia.

Con el modo PostgreSQL seleccionado y sin variables de conexión, el launcher
no mostró un login alternativo en memoria y presentó el diálogo genérico
`Failed to launch JVM`. Esto es evidencia de que no se observó una sesión de
respaldo, pero el mensaje no identifica la causa interna y debe mejorarse o
diagnosticarse antes de una entrega operativa. La desinstalación MSI terminó
con código 0, quitó la entrada de programa y los accesos directos del menú
Inicio/escritorio; no se había creado almacenamiento comercial local y no se
tocó base de datos alguna.

No se completó una transacción funcional desde JavaFX: alta/entrada de
producto, venta, abono, compras/recepción, generación/apertura de PDF ni una
sesión conectada a PostgreSQL siguen pendientes de prueba manual. Las pruebas
visuales descritas no equivalen a esas comprobaciones ni a validación sobre
Windows 10/11 en otros equipos.

## Limitaciones de esta versión de empaquetado

- Falta el logo independiente y el ICO oficial.
- El MSI de prueba no tiene firma digital; falta certificado y proceso de firma.
- No se realiza recorrido completo de cada módulo desde el instalador por el
  script automatizado.
- Las 62 integraciones PostgreSQL fueron omitidas en esta ejecución local; no
  se atribuyen como aprobadas. La persistencia desde la interfaz no se probó.
- El MSI histórico de PR #28 mostró `Failed to launch JVM` al probar una
  configuración PostgreSQL inválida. El código actual presenta una ventana
  propia con **Reintentar** y **Salir**; falta verificar ese manejo de error en
  un equipo destino después de instalar este artefacto.
- El empaquetado y las pruebas automáticas no validan la instalación en todos
  los builds de Windows 10/11 ni la política antivirus de cada equipo.
- SMTP real y migraciones automáticas siguen deshabilitados.
