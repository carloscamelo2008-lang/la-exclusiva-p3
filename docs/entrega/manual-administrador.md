# Manual del administrador

## Inicio y cuentas

Inicia sesión con una cuenta administradora creada durante el primer inicio o por un administrador autorizado. Crea una cuenta individual para cada persona y asigna el rol que corresponda. No compartas cuentas: las nuevas ventas y pagos conservan la identidad que los registró.

Al cerrar el turno, usa **Cerrar sesión**. No dejes la aplicación abierta con la sesión de otra persona.

## Productos e inventario

1. Registra productos con un identificador/SKU confirmado, nombre, presentación, tipo de envase y capacidad por canasta.
2. Registra cada precio de venta vigente por separado. Verifica el valor antes de guardar.
3. Vincula una fotografía únicamente cuando su SKU se haya confirmado. La imagen es un archivo local; incluye la carpeta `Productos` en los respaldos.
4. Aumenta existencias mediante una entrada confirmada o mediante pedido y recepción de mercancía. Emitir un pedido no altera existencias; solo la recepción confirmada ingresa unidades. Revisa Inventario y su historial después de la operación.

No cargues por conjetura SKU, precios, saldos, costos ni capacidad de envases. Sigue [Carga de datos comerciales](carga-datos-comerciales.md).

## Ventas, cartera y Caja

- Registra ventas de contado o crédito con sus productos y cantidades revisados. El vendedor comercial se mantiene separado del usuario que registra la venta. El administrador no suplanta cuentas; el trabajador opera según su propio rol y vendedor asignado.
- Para una venta a crédito, identifica al cliente. Registra cada abono desde la operación de cartera correspondiente; los pagos quedan en el historial y actualizan Caja en la misma transacción.
- Consulta Cartera y Caja después de un pago. Un PDF de estado de cuenta es informativo; no es factura electrónica DIAN.
- Los ingresos y egresos manuales de Caja deben reflejar una operación real y autorizada. Conserva el soporte fuera del sistema según la política del negocio.

## Obligaciones a proveedores

Pedidos y recepciones no crean deuda ni egreso. En **Compras y recepción → Obligaciones y pagos a proveedores**, registra únicamente un monto original confirmado por el negocio y un concepto/soporte. Asociar un pedido es opcional; debe corresponder al mismo proveedor.

Selecciona la obligación, indica el abono y el medio de pago, revisa la confirmación y registra. El sistema crea el egreso conciliado en Caja y actualiza el saldo juntos. Las referencias idempotentes se muestran junto a los formularios: si una operación queda incierta, conserva la referencia, los datos y la selección; consulta y reintenta con los mismos valores. No inventes vencimientos, intereses ni condiciones de crédito.

## Reportes y cierre

Consulta reportes por fecha y revisa los filtros antes de exportar o generar un PDF. Los informes se guardan en `Reportes`; conserva los PDF existentes, pues cada uno representa la instantánea consultada.

Al cierre, compara caja, cartera, obligaciones a proveedores e inventario con soportes y movimientos del día. Genera un respaldo verificado y guárdalo fuera del computador operativo. Para restaurar, usa el [procedimiento operativo](respaldos-y-restauracion.md) en un equipo o laboratorio aislado.
