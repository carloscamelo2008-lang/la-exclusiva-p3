# Cierre de experiencia comercial — Desarrollador 2

Base: develop b170614 (PR #36, #41 y #42 integrados). Rama: feature/commercial-ui-close.

## Disponible y conectado

- Seguimiento: consulta identificada por cliente, limpieza al cambiar selección, estados actualizada/fallida y separación de escritura confirmada y refresco fallido. Los avisos inciertos persisten en el menú durante la misma sesión; nunca se confirma una operación solo por consultar ni se repite una escritura automáticamente. Logout, cambio de identidad y revocación invalidan el contexto. No hay correo comercial.
- PDF: CustomerAccountStatementService produce la única instantánea financiera. El generador no consulta repositorios ni recalcula reglas financieras. Presenta líneas históricas del PR #41, ID del producto y nombre histórico (No registrado si falta), precios unitarios, subtotales, abonos, ventas pagadas/pendientes, saldo histórico y obligaciones individuales. Los movimientos explican el saldo y no se suman de nuevo. Medios desconocidos: No registrado.
- StatementInformation es una proyección no financiera del mismo cliente bajo VIEW_PORTFOLIO. No expone perfil administrativo, notas o credenciales. El compromiso y la llave, consultados por separado, no modifican la instantánea financiera. La llave solo aparece si está configurada y tiene ambas verificaciones existentes. Un fallo no provoca fallback en la ruta comercial consolidada.
- Logo oficial JPEG interno, sin recortar, recolorear ni deformar. Se incrusta una vez por documento y se reutiliza. Cliente en todas las páginas; sección y venta en continuaciones; aviso legal único por página. La carpeta configurable y CREATE_NEW permanecen en AccountStatementReportStore; no se sobrescriben reportes.
- Cartera: sección de obligaciones individuales con consulta por cliente, importe original, pendiente, historial y abono dirigido. El servicio sigue validando saldos, permisos, transacción e idempotencia. El controlador no registra movimientos adicionales en Caja. La recuperación conserva obligación, cliente, importe, medio y clave al navegar, incluso con saldo cero o al consultar otro cliente; una consulta fallida no cambia la intención. Solo REGISTER_PAYMENT permite abonar; WORKER conserva su permiso existente.
- Vendedores conserva su catálogo y altas; una ayuda distingue este registro de las cuentas y permisos de Gestión de Usuarios. No existe un segundo formulario de trabajador.
- Caja mantiene facturación, recaudos y egresos separados. La interfaz aclara que saldo de caja no equivale a utilidad y permite filtrar retiros por categoría; no inventa costos o ganancias.

## Recorrido de revisión

1. Entrar con una cuenta emitida por la composición activa. Abrir Cartera y seleccionar cliente, venta u obligación concreta. Al cambiar cliente se limpian los datos anteriores.
2. En obligaciones, seleccionar el destino, introducir importe y medio, revisar el resumen y confirmar. Cancelar no escribe. Un rechazo no se interpreta como pago. Si la respuesta se pierde, usar Recuperar el mismo abono sin cambiar su referencia; no hay reintentos automáticos.
3. Tras una confirmación, actualizar Cartera. Si falla el refresco, no repetir el pago. Un resultado incierto se conserva hasta resolverlo con el servicio idempotente. Este contexto no persiste al cerrar la aplicación.
4. En Alertas y recordatorios, seleccionar cliente y generar el PDF. Abrir la carpeta de reportes. El documento es informativo, no factura electrónica. Tras un abono, generar otro PDF: debe contener la nueva instantánea y conservar el archivo anterior.
5. En Inventario, importar manualmente solo la fotografía cuyo SKU haya confirmado Carlos; previsualizar y comprobarla en Ventas. No hay semillas ni asignaciones automáticas.

## Matriz de aceptación y límites de evidencia

| Caso | Evidencia de esta entrega | Límite |
|---|---|---|
| A1 | Pruebas de arranque seguro en suite | PostgreSQL nuevo omitido |
| A2 | Pruebas de sesiones, permisos y recuperación; capturas admin/worker | No sustituye recorrido con cuentas auténticas |
| A3 | Regresiones existentes de clientes en suite | Sin cargar clientes comerciales |
| A4 | Presentación autenticada y selector vigente preservados | Bloqueado por J1/caso de uso de Carlos |
| A6 | Regresiones de venta/idempotencia existentes | PostgreSQL omitido en esta rama |
| A8 | Siete regresiones nuevas de interfaz de obligaciones y servicios existentes | Memoria real de pruebas, no PostgreSQL |
| A9 | PDF consolidado antes/después de abono en memoria, líneas y totales; todas las páginas renderizadas | No se afirma nueva validación JDBC |
| A10 | Regresiones de pedidos/recepciones existentes | J2 no integrado |
| A12 | Regresiones de Caja y restricciones de rol; aviso no utilidad | Sin nueva fórmula de ganancias |
| A13 | Seis importaciones oficiales y relectura con nuevo almacén temporal | Sin SKU confirmado ni asociación automática |
| A14 | Pruebas JDBC presentes pero omitidas | Reapertura comercial PostgreSQL pendiente |
| A16 | Partes disponibles verificadas aisladamente | Pendiente J1, J2, orquestación y aceptación conjunta |

Temurin 17.0.21+9, `mvn -o clean verify`: 1111 casos, 1029 aprobados, 82 PostgreSQL omitidos, cero fallos y errores. Las 127 dirigidas se solapan con el total. Capturas de escenas JavaFX reales: 1280x800 y 800x600, ambos roles, con desplazamiento en tablas y formularios. No se afirma una prueba manual completa de teclado ni una ejecución comercial del dueño.

Las evidencias (logs completos, fuentes de harness externos, PDF, páginas renderizadas, ocho capturas e índice) se conservan fuera del repositorio. No se publican imágenes de pruebas, credenciales o datos comerciales.

## Dependencias externas reales

- J1 y la orquestación de Carlos: identidad persistente de la cuenta que realiza cada nueva venta. Hasta su integración se conserva sellerId y el selector autorizado del administrador; no se atribuyen ventas históricas a usuarios actuales.
- J2 y su vínculo transaccional con Caja: obligaciones/pagos de proveedores. No se crean pantallas que simulen ese contrato ni egresos al emitir pedidos.
- Confirmación de las seis asociaciones SKU/foto; el README del catálogo aún las califica como propuestas y señala la ambigüedad Águila/Aguilita. Precios, costos y stock auténticos pertenecen al dueño/Carlos.
- Laboratorio PostgreSQL para el nuevo PR: no hay Docker local disponible. Las barreras actuales de Actions autorizan PR concretos; no se ampliaron ni debilitaron. La ejecución satisfactoria del PR #36 es antecedente, no prueba de este HEAD. Se requiere validación PostgreSQL autorizada del nuevo HEAD y aceptación A14/A16.
- Revisiones de Carlos y Jesús y aceptación manual de negocio. Ningún PR se fusiona automáticamente.

## Actualización de integración — PR #43

Integrado origin/develop 7e1dfc7 por merge normal 6f534456, sin conflictos. PR #43 agrega aceptación financiera, reinicio y recuperación del laboratorio; no incorpora J1 ni J2 y no cambia contratos productivos. El árbol src/main de nuestra rama se conserva idéntico al HEAD anterior. Las barreras de autorización recibidas se conservan sin modificaciones propias.

Temurin 17.0.21+9: 52 barreras aprobadas; dirigidas 55 casos (35 aprobados, 20 PostgreSQL omitidos, cero fallos/errores). Verificación general definitiva: 1115 casos, 1029 aprobados, 86 PostgreSQL omitidos, cero fallos/errores. Los cuatro casos adicionales son integraciones PostgreSQL y se omiten fuera del laboratorio autorizado. No se suman ejecuciones ni se sustituye la validación PostgreSQL del HEAD nuevo por resultados del PR #43. Persisten las dependencias y límites documentados arriba.

## Correcciones bloqueantes de resultados inciertos — PR #44

La frontera es la invocación al servicio, no el tipo de excepción. IndividualObligationsController valida la selección, el importe, los permisos y la confirmación antes del envío. Después de invocar paymentOperation, cualquier RuntimeException sin resultado inequívoco conserva el cliente, la obligación, el importe, el medio y la clave originales. La recuperación no acepta valores editados ni crea otra intención. Una SecurityException del servicio no equivale por sí sola a revocación: se comprueba por separado la sesión antes de cerrar el contexto.

CollectionsController distingue las validaciones anteriores al envío de saveProfile de las excepciones posteriores. Después de invocarlo conserva un aviso incierto para revisión manual, también ante IllegalArgumentException o SecurityException. No reintenta ni desbloquea nuevas escrituras por consultar. La revocación real o el cambio de identidad siguen cerrando el contexto. Incluso una excepción de validación recibida del servicio sin escritura observada se trata conservadoramente, porque el controlador no tiene prueba de rollback.

Regresiones JavaFX con servicios reales en memoria: persistencia seguida de IllegalArgumentException y SecurityException con sesión válida; misma intención al reconstruir el controlador, un solo pago y un solo movimiento de Caja; aviso de Seguimiento conservado al cambiar de pantalla/cliente, sin segunda llamada accidental. Se mantienen los casos de revocación y cambio de cuenta. Pruebas dirigidas: 46 aprobadas, cero fallos/errores/omitidas. Verificación general Temurin17.0.21+9: 1117 casos, 1031 aprobados, 86 PostgreSQL omitidos, cero fallos/errores. No se ejecutaron bases comerciales ni se alteraron barreras, contratos financieros o transacciones.
