# Instalación en Windows

## Requisitos

- Windows 10 u 11 de 64 bits.
- MSI o `app-image` generado con el script del repositorio. El paquete incluye un runtime Java 17; no requiere instalar Java ni un IDE.
- PostgreSQL 18 instalado y activo en el mismo equipo. La aplicación comercial admite conexión local (`localhost` o `127.0.0.1`) y no usa la base de pruebas.
- Permiso de instalación por usuario y espacio para la base, productos/fotografías, PDF y respaldos.

El MSI no instala ni configura PostgreSQL, no crea usuarios ni aplica migraciones al abrir la aplicación. La primera versión de prueba no está firmada y puede mostrar una advertencia de SmartScreen.

## 1. Construir o recibir el paquete

Para construir en Windows desde la raíz del repositorio, con JDK 17 y Maven disponibles:

```powershell
.\scripts\package-windows.ps1 -Target all
```

El artefacto y `validation-summary.txt` quedan en una subcarpeta nueva bajo `dist\windows-package\`. El MSI se debe generar en Windows; el paquete incluye el runtime Java y bibliotecas JavaFX para Windows. El ICO oficial y la firma digital del instalador continúan pendientes mientras no se aprueben/proporcionen.

Instala el MSI por usuario y abre **La Exclusiva** desde Inicio. Para usar `app-image`, descomprime la carpeta completa y abre `La Exclusiva.exe`; no muevas el ejecutable fuera de esa carpeta.

## 2. Preparar una base nueva

1. Instala y arranca PostgreSQL 18. El motor y las credenciales pertenecen a la administración del negocio.
2. Con un rol instalador, crea una base vacía `la_exclusiva` con codificación UTF-8.
3. Desde la raíz del repositorio ejecuta el instalador SQL en una consola controlada:

   ```powershell
   psql -X -h localhost -p 5432 -U rol_instalador -d la_exclusiva -v ON_ERROR_STOP=1 -f database/deployment/install.psql
   ```

   Verifica `public.schema_migration`: debe registrar las 22 versiones, de `V001`/`V002`/`V004` y `V100` a `V118`. El instalador se limita a esquemas vacíos; no lo ejecutes sobre una base existente ni lo reintentes después de un fallo parcial.
4. Crea el rol aplicativo sin privilegios de dueño ni superusuario y asígnale los permisos mínimos documentados en [PostgreSQL y JDBC](../../database/README.md#instalación-comercial-y-rol-aplicativo). La aplicación debe conectarse con ese rol, no con el instalador.
5. Antes de abrir la aplicación, asigna en el proceso `LAEXCLUSIVA_PERSISTENCE_MODE=postgres`, `LAEXCLUSIVA_DB_URL=jdbc:postgresql://127.0.0.1:5432/la_exclusiva`, `LAEXCLUSIVA_DB_USER` y `LAEXCLUSIVA_DB_PASSWORD`. El arranque valida la conexión, los permisos y V118. No hace fallback a memoria ni aplica migraciones.
6. En una base vacía, completa el asistente del primer administrador. Usa una contraseña individual; no la pongas en el repositorio ni en el instalador. Después inicia sesión y verifica la cuenta antes de crear otras.

La aplicación lee las credenciales de variables de entorno del proceso. Para una sesión de PowerShell, no las guardes con `setx`, en accesos directos ni en un archivo del proyecto. Pide al administrador de TI que prepare un mecanismo local de inicio que recupere el secreto de un almacén aprobado y lo exponga al proceso solo durante la ejecución. Ese mecanismo de almacén/inicio no forma parte de este instalador.

Las actualizaciones de bases existentes requieren respaldo verificado, revisión de versión y un procedimiento incremental sobre una copia aislada antes de cualquier cambio comercial. Para V117, el cambio actual es V118; sigue [el procedimiento de V117 a V118](../operational-backup-restore.md#ensayo-incremental-de-v117-a-v118). No uses el instalador completo sobre un esquema existente.

## 3. Carpetas y datos

Las fotografías se guardan bajo `%USERPROFILE%\La Exclusiva\Productos` y los estados de cuenta PDF bajo `%USERPROFILE%\La Exclusiva\Reportes`. Configura/respalda también estas carpetas; no están en PostgreSQL. El procedimiento [de respaldo y restauración](respaldos-y-restauracion.md) incluye esos archivos.

Un arranque fallido presenta opciones **Reintentar** o **Salir**. Revisa que PostgreSQL esté activo, las variables correspondan a la base local correcta, el rol aplicativo tenga sus privilegios y el esquema llegue a V118. No cambies el modo a `memory` para sortear un error; ese modo no guarda datos al cerrar.
