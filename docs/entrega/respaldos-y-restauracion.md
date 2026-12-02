# Respaldos y restauración

Consulta el procedimiento completo y actualizado en [Respaldo y recuperación operativa](../operational-backup-restore.md). Cubre PostgreSQL hasta V118, fotografías y reportes PDF.

Reglas de operación:

- Genera el respaldo desde la herramienta documentada; no copies el directorio de datos de PostgreSQL mientras el servicio está activo.
- Conserva base de datos, `%USERPROFILE%\La Exclusiva\Productos` y `%USERPROFILE%\La Exclusiva\Reportes` en el conjunto del respaldo.
- Guarda una copia cifrada fuera del computador del punto de venta y limita quién puede leerla.
- Ejecuta el ensayo de restauración aislada. La evidencia `NO_EJECUTADA` o `FALLIDA` no equivale a un respaldo validado.
- La restauración a una base comercial o una migración comercial exige revisión del destino, autorización del dueño y plan/ventana de mantenimiento. Los ensayos documentados trabajan sobre datos ficticios aislados.
