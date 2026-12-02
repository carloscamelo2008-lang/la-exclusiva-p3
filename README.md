# La Exclusiva P3

Aplicación de escritorio para gestionar catálogo, inventario, compras, ventas, cartera y caja del negocio La Exclusiva. El cliente JavaFX usa Java 17 y requiere PostgreSQL para la operación comercial normal. El almacenamiento en memoria se selecciona explícitamente para pruebas o recorridos controlados sin persistencia; no es el arranque comercial.

## Funciones disponibles

- Inicio de sesión, sesiones revocables, permisos y administración de usuarios.
- Clientes, vendedores, catálogo, inventario, ventas y pagos idempotentes.
- Proveedores, pedidos de compra y recepción integrada al inventario.
- Cartera separada entre deuda de ventas y deuda general; pagos y movimientos de caja.
- Asistente explicable de cartera con seguimiento, recomendaciones, estados de cuenta PDF y avisos semanales sujetos a revisión administrativa.
- Auditoría básica de cambios administrativos y de intentos de envío de estados de cuenta.

El asistente de cartera usa reglas y datos registrados; no es un modelo de aprendizaje automático ni una predicción sobre las personas. Las nuevas altas de clientes reciben un ID `CLI-<UUID>`; el límite de crédito se retiró de la regla comercial y V113 archiva sus valores históricos. El fiado se controla por saldo de cada venta. La identificación documental aún requiere definición de tipo, obligatoriedad y validación con el negocio. `purchase_order` corresponde a compras a proveedores. La aplicación todavía no modela pedidos a domicilio de clientes ni seguimiento de entregas.

El estado y los límites de la transformación comercial están en [docs/commercial-transformation.md](docs/commercial-transformation.md). No se considera terminada la operación comercial mientras falten los contratos de actor de venta, obligaciones generales individualizadas, cuentas por pagar y los datos reales que debe validar Carlos.

## Requisitos y verificación

Se requieren Java 17 y Maven:

```powershell
mvn clean verify
```

En Linux sin servidor gráfico, las pruebas JavaFX pueden ejecutarse con Xvfb:

```bash
xvfb-run -a mvn clean verify
```

## Ejecutar JavaFX

El punto de entrada predeterminado inicia JavaFX:

```powershell
mvn exec:java
```

Configura `LAEXCLUSIVA_DB_URL`, `LAEXCLUSIVA_DB_USER` y `LAEXCLUSIVA_DB_PASSWORD` antes de abrir la aplicación. El arranque comercial exige PostgreSQL con un destino único en `localhost` o `127.0.0.1`, una URL sin parámetros y un esquema verificado hasta V118. Si la verificación falla, la pantalla de arranque ofrece **Reintentar** y **Salir**. En una base sin cuentas, el asistente solicita usuario, contraseña y confirmación antes de mostrar el login. Una cuenta desactivada también impide reabrir el alta inicial.

Las fotografías opcionales se almacenan fuera de PostgreSQL en `%USERPROFILE%\La Exclusiva\Productos` (`LAEXCLUSIVA_PRODUCT_IMAGES_DIR`). Los informes PDF se guardan en `%USERPROFILE%\La Exclusiva\Reportes` (`LAEXCLUSIVA_REPORTS_DIR`). Ambas carpetas deben incluirse en el respaldo; el arranque no aplica V113/V114.

El destino local es una decisión de producto para el despliegue del punto de venta. PostgreSQL y las composiciones internas de prueba admiten otros destinos. El modo `memory` queda disponible como composición interna para pruebas automatizadas o recorridos controlados. El arranque comercial usa exclusivamente PostgreSQL y tiene desactivados el envío y la simulación de correo.

## Seleccionar PostgreSQL

La aplicación utiliza PostgreSQL por defecto; puede fijarse también con `LAEXCLUSIVA_PERSISTENCE_MODE=postgres`, junto con `LAEXCLUSIVA_DB_URL`, `LAEXCLUSIVA_DB_USER` y `LAEXCLUSIVA_DB_PASSWORD`. La configuración inválida o un esquema incompleto debe fallar de forma segura; no se cambia automáticamente a memoria. Seleccionar `memory` es una opción de pruebas y no proporciona persistencia comercial.

Las migraciones no se ejecutan automáticamente. Antes de aplicar una migración, verifica el destino y su versión; nunca uses la base de desarrollo o producción para pruebas. La guía de entorno y el contrato están en [database/README.md](database/README.md) y [database/jdbc-integration-contract.md](database/jdbc-integration-contract.md).

## Asistente de cartera y privacidad

El contrato del tablero y las reglas de seguimiento, estados de cuenta y auditoría están documentados en [docs/collection-reminders-security.md](docs/collection-reminders-security.md). El envío de correo real no está habilitado en la ruta de producción; los datos históricos de avisos permanecen auditables. El estado de cuenta es informativo, no es factura electrónica DIAN ni confirma que un pago haya sido recibido.

## Organización

- `src/main/java/com/laexclusiva/model`: modelos y reglas de dominio.
- `src/main/java/com/laexclusiva/repository`: puertos y adaptadores de persistencia.
- `src/main/java/com/laexclusiva/service`: casos de uso, autorización y coordinación transaccional.
- `src/main/java/com/laexclusiva/ui`: composición JavaFX, vistas y controladores.
- `database/migrations`: migraciones SQL versionadas y no automáticas.
- `docs/ai-usage`: bitácoras individuales de asistencia de IA.

## Documentación

- [Guía de PostgreSQL y JDBC](database/README.md)
- [Documentación de entrega e instalación en Windows](docs/entrega/README.md)
- [Procedimiento de empaquetado Windows](docs/windows-packaging.md)
- [Respaldo y recuperación operativa](docs/operational-backup-restore.md)
- [Contrato de integración JDBC](database/jdbc-integration-contract.md)
- [Asistente de cartera, recordatorios y auditoría](docs/collection-reminders-security.md)
- [Bitácoras de uso de IA](docs/ai-usage/README.md)
- [Integración JavaFX de compras](docs/purchases-javafx-integration.md)
- [Estado de transformación comercial](docs/commercial-transformation.md)

Los cambios se proponen mediante Pull Requests a `develop`; no se integra directamente a `main`.
