# Pruebas, aceptación y límites

**Fecha de corte:** 2 de diciembre de 2026. **Rama candidata:** `feature/final-commercial-delivery`, basada en `origin/develop`.

La candidata pasa la suite automatizada y genera un instalador MSI que fue instalado, abierto y desinstalado en este Windows. Sigue pendiente la aceptación comercial con datos del dueño y la revisión de Daniel y Jesús. No se abrió ni modificó una base comercial.

## Estado por módulo

| Módulo | Evidencia de esta candidata | Aceptación pendiente |
| --- | --- | --- |
| Inicio, configuración y usuarios | Inicio seguro y asistente del primer administrador observados en app-image/MSI. Suite de arranque, seguridad y administración aprobada. | Completar el alta inicial y probar login/logout con cuentas aprobadas en el equipo de destino. |
| Roles, permisos y sesiones | Pruebas de permisos de trabajador/administrador, sesiones y autoridad de venta; la venta conserva actor y vendedor por separado desde V117. | Revisión de D1 por Daniel; recorrido manual con cuentas de prueba. |
| Catálogo, precios y fotografías | CRUD y almacén de imágenes con pruebas de servicio, repositorio y presentación. | Cargar catálogo, precios y fotos del negocio. No asignar fotos a SKU ambiguos sin confirmación. |
| Inventario, entradas, salidas y envases | Repositorio JDBC y flujo de compras/recepción probados sobre PostgreSQL 18; movimientos mantienen transacción e idempotencia. | Confirmar cantidades iniciales y unidades/envases reales con el dueño. |
| Vendedores y responsable de venta | Identidad del usuario registrado independiente del vendedor comercial; no se agregó selector de suplantación. | Daniel debe revisar que D1 conviva con su pantalla/contratos integrados. |
| Ventas de contado, crédito y pagos | Suites PostgreSQL de ventas y operaciones financieras aprobadas; idempotencia y rollback incluidos. | Recorrido de caja con cuentas ficticias autorizadas en el equipo del negocio. |
| Clientes, cartera, deudores y obligaciones individuales | Consultas y pagos de cartera cubiertos por suites PostgreSQL y pruebas de servicio/controlador. | Importar saldos y validar su conciliación con el dueño. |
| Compras y recepción | Siete pruebas PostgreSQL del flujo de compras/recepción aprobadas. Recibir mercancía no crea por sí solo una deuda. | Confirmar pedidos y existencias iniciales reales. |
| Cuentas por pagar a proveedores (J2) | V118 agrega obligaciones explícitas, saldo original, abonos, saldo pendiente y pago idempotente que registra egreso de Caja en la misma transacción. Siete pruebas PostgreSQL de compras/J2 aprobadas. | Jesús debe revisar V118 y compatibilidad con sus contratos antes del merge. Cargar deudas reales solo con aprobación del dueño. |
| Caja, ingresos, egresos y pagos | Operaciones financieras PostgreSQL, vínculo con pagos y rollback transaccional aprobados. | Conciliar una jornada ficticia con el responsable de Caja. |
| Seguimiento, reportes y PDF | Pruebas automatizadas de reportes, estados de cuenta y generación/almacenamiento PDF aprobadas. | Revisar un PDF y reporte con datos reales autorizados antes de operar. |
| Respaldos y restauración | 46 regresiones aprobadas en Windows PowerShell 5.1 y 46 en PowerShell 7.6.9. Paquete real de prueba validado y restaurado a una base nueva: 25 tablas, esquema V118 y huellas coincidentes. | El laboratorio Docker del script no se ejecutó: Docker no está instalado. La restauración directa se hizo solo dentro del clúster PostgreSQL temporal aislado. |
| Interfaz JavaFX | App-image y MSI abrieron el asistente del primer administrador. Con PostgreSQL sin configurar se observó «Arranque bloqueado» con «Reintentar» y «Salir». Pruebas automatizadas JavaFX aprobadas. | No se completó el recorrido visual transaccional de todos los módulos ni se ingresaron credenciales en la interfaz. |
| Instalación Windows | MSI por usuario instalado y desinstalado con código 0; el ejecutable se abrió conectado a la base sintética y sin conexión. La base de prueba permaneció en V118 tras desinstalar. | Instalar y aceptar en el computador de destino; el paquete de esta prueba no tiene firma ni el ICO aprobado. |

## Resultados reproducibles

- `mvn clean verify` con Java 17 y PostgreSQL 18 aislado (`127.0.0.1:55432`, base `la_exclusiva_test`): **1.124 pruebas, 1.091 aprobadas, 0 fallidas, 0 errores y 33 omitidas**. Las omitidas son integraciones optativas que requieren otro escenario/configuración; no se cuentan como aprobadas. Incluye las suites activas de ventas, compras/J2, cartera/caja, productos, inventario, bootstrap y verificador de PostgreSQL.
- Build del instalador (`mvn clean verify`, variables JDBC/SMTP retiradas por el script): **1.124 pruebas, 1.036 aprobadas, 0 fallidas, 0 errores y 88 omitidas**. Es un contexto distinto del ensayo PostgreSQL anterior.
- Regresiones de backup: **46/46** en Windows PowerShell 5.1 y **46/46** en PowerShell 7.6.9.
- Instalador `database/deployment/install.psql` aplicado a la base sintética nueva `la_exclusiva_packaging_test`: 22 migraciones, última `V118`. El respaldo produjo manifiesto `VALIDO`; la restauración a `la_exclusiva_restore_lab` terminó con 25 tablas, `V118` y todas las huellas de contenido coincidentes.
- La comprobación visual no creó el primer administrador ni ingresó contraseñas. Los detalles del MSI, hash, instalación, pantallas y desinstalación están en `dist/windows-package/20261202-094547-e7bb4e6e/installation-verification.txt`; el resumen del build está en `validation-summary.txt`.

## Pendientes para entregar al dueño

1. **Daniel:** revisar D1 (actor persistido, vendedor asociado, autorización y formulario integrado).
2. **Jesús:** revisar J2/V118 y confirmar compatibilidad con su trabajo antes de integrar.
3. **Dueño/administrador del negocio:** entregar y confirmar productos, SKU, precios, inventario, vendedores, clientes, cartera, proveedores y saldos. Confirmar cada asociación ambigua de fotografía.
4. **TI/administrador:** preparar PostgreSQL 18 en el equipo destino, rol aplicativo de privilegios mínimos y mecanismo local aprobado para exponer credenciales al proceso. Aplicar el esquema según la guía; no reutilizar la base de prueba.
5. **Administrador y trabajador autorizados:** completar una aceptación manual con cuentas ficticias controladas: primer acceso, permisos, compras/recepción, ventas, abonos, caja, reportes/PDF, reinicio y persistencia. Conciliar inventario, Caja y Cartera antes de cargar datos reales.
6. **Dueño/identidad visual:** proporcionar logo/ICO aprobados y, si la política del negocio lo exige, certificado y proceso de firma del MSI.

El estado del PR, la solicitud de revisores y CI se registra en la bitácora al publicar la rama. No se hizo merge ni despliegue. La aceptación de la rama no autoriza por sí sola operar sobre una base comercial.
