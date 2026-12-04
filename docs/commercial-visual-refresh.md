# Modernización visual comercial

## Cambios

- Se adoptó AtlantaFX 2.0.1 (`PrimerLight`) como base de controles y se centralizó la paleta azul, blanca y amarilla, además de estilos de formularios, tablas, estados y tarjetas en `theme.css` y `navigation.css`.
- El login ahora usa una tarjeta centrada con mensajes de error legibles. El menú y el dashboard tienen jerarquía visual común y navegación compacta. Los diálogos reutilizan la misma hoja corporativa mediante `ThemeSupport`.
- Se reemplazaron estilos inline de FXML por clases compartidas. No cambiaron handlers, permisos ni servicios comerciales.

## AtlantaFX y compatibilidad

[AtlantaFX 2.0.1](https://github.com/mkpaz/atlantafx/tree/v2.0.1) publica la coordenada Maven `io.github.mkpaz:atlantafx-base:2.0.1` y declara JavaFX 17+ en su README. El POM del tag fija Java 17 y compila los módulos de AtlantaFX con JavaFX 20. El proyecto mantiene Java 17 y JavaFX 17.0.2; excluye la transitiva `javafx-controls` de AtlantaFX y conserva la dependencia directa existente.

La salida comprobada de `maven-dependency-plugin:3.8.1:tree` contiene `javafx-controls:win:17.0.2`, `javafx-graphics:win:17.0.2` y `atlantafx-base:2.0.1`, sin módulos JavaFX 20. La suite visual se ejecutó sobre JDK 17 y JavaFX 17.0.2, y el arranque y MSI de Windows se validaron con runtime incluido. AtlantaFX 3.0.0 no se adoptó: su [documentación oficial](https://github.com/mkpaz/atlantafx/releases/tag/v3.0.0) requiere Java 25 y JavaFX 27.

## Auditoría y alcance

- Se revisaron los FXML de las vistas comerciales, las dos hojas CSS y los recursos visuales del menú, login, inventario y mascota. El producto no mostraba referencias académicas ni accesos de demostración. La demo interna y sus datos siguen aislados en `src/test`; el empaquetador verifica que no entren en el JAR de escritorio.
- No se eliminó ningún archivo: `main_menu_modern.fxml` sigue cubierto por una prueba de paridad con el menú principal; las capturas históricas, scripts de respaldo y recursos tienen uso o valor técnico documentado.
- No hay cambios en `database/`, migraciones, PostgreSQL V118, versiones de Java/JavaFX ni reglas de ventas, inventario, caja, cartera, compras o usuarios. Las variables JDBC y SMTP se retiraron del proceso durante la validación; no se usó ni modificó una base real.

## Capturas

Las escenas se capturaron con JavaFX real; los dashboard y módulos usan fixtures ficticios en memoria. Las resoluciones incluyen 1280×800, 1024×768, 800×600 y formularios compactos de 560×600.

| Pantalla | Antes | Después |
| --- | --- | --- |
| Login | [PNG](ui-review/commercial-refresh/before/login.png) | [PNG](ui-review/commercial-refresh/after/login.png) |
| Dashboard 1280×800 | [PNG](ui-review/commercial-refresh/before/dashboard-1280x800.png) | [PNG](ui-review/commercial-refresh/after/dashboard-1280x800.png) |
| Dashboard 1024×768 | [PNG](ui-review/commercial-refresh/before/dashboard-1024x768.png) | [PNG](ui-review/commercial-refresh/after/dashboard-1024x768.png) |
| Dashboard 800×600 | [PNG](ui-review/commercial-refresh/before/dashboard-800x600.png) | [PNG](ui-review/commercial-refresh/after/dashboard-800x600.png) |
| Ventas | [PNG](ui-review/commercial-refresh/before/sales.png) | [PNG](ui-review/commercial-refresh/after/sales.png) |
| Caja | [PNG](ui-review/commercial-refresh/before/cash.png) | [PNG](ui-review/commercial-refresh/after/cash.png) |
| Inventario 560×600 | [PNG](ui-review/commercial-refresh/before/inventory-560x600.png) | [PNG](ui-review/commercial-refresh/after/inventory-560x600.png) |
| Compras 560×600 | [PNG](ui-review/commercial-refresh/before/purchases-560x600.png) | [PNG](ui-review/commercial-refresh/after/purchases-560x600.png) |
| Cartera 800×600 | [PNG](ui-review/commercial-refresh/before/portfolio-payment-800.png) | [PNG](ui-review/commercial-refresh/after/portfolio-payment-800.png) |

El diálogo de confirmación posterior se incluye como [captura](ui-review/commercial-refresh/after/confirmation-dialog.png).

## Verificación

`package-windows.ps1 -Target all`, con JDK 17.0.18 y Maven 3.9.16: **1125 pruebas, 1037 aprobadas, 88 omitidas, 0 fallidas y 0 errores**. Se generaron el app-image y el MSI 1.0.0. El smoke test confirmó que la aplicación inicia y bloquea el acceso comercial cuando faltan las credenciales PostgreSQL; no intentó conectarse a un servidor.
