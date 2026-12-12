# TokuTienda (app Android)

App para manejar las tiendas hechas con el motor (`~/Escritorio/_MOTOR_TIENDA`) desde el teléfono,
sin abrir el navegador. Kotlin con vistas armadas en código, igual que Pandi Calculadora.

- **Lista de tiendas** (`Tiendas.kt`, preferencias «tiendas»): empieza vacía
  (desde la 1.1; a quien tenía la 1.0 se le sacan una vez las tres que venían de fábrica, clave
  «sinPredefinidas»). Se pueden agregar (alcanza con escribir «mitienda.com»), cambiar y borrar. Si el
  nombre se deja vacío, la app lo toma de la tienda (`TIENDA_SETTINGS.store_name`). Al iniciar abre la
  tienda marcada con «Abrir esta tienda directo al iniciar la app» (clave «fija»); si no hay ninguna
  marcada y hay una sola tienda, esa; si no, la lista.
- **Solo la caja** (desde la 1.2): muestra `<tienda>/caja` en una vista web propia, con su propio
  ingreso de usuario. La sesión queda guardada. No deja abrir otras páginas de la tienda (solo `/caja`,
  `/api/…` y `/static/…`) y esconde «Ir al panel» con CSS (no borrarlo: la caja lo usa al entrar y se
  traba). Si la tienda no tiene `/caja` (404) avisa que hay que actualizarla.
  Pantalla completa, sin barra propia (solo una rayita de carga). Atrás vuelve de página y, al llegar
  al comienzo, a la lista de tiendas; Atrás en la lista cierra la app.
  Enlaces de otros sitios (WhatsApp, Mercado Pago…) se abren en su app.
- Lo que la vista web sola no trae, resuelto en `MainActivity.kt`:
  - Fotos de productos: galería o cámara; «Sacar foto» (`capture=`) abre la cámara directo.
  - Cámara para el lector de códigos (caja, consultar precios). **El `BarcodeDetector` de la vista web
    cierra la app** (pide Google Play Services en el manifiesto): se borra al empezar cada página
    (`AL_EMPEZAR`, con androidx.webkit) y la tienda usa ZXing.
  - «Decir en voz alta»: la vista web no habla; `speechSynthesis` se reemplaza por la voz del
    teléfono (TextToSpeech) a través de `TokuTiendaApp.hablar/callar`.
  - Imprimir (tickets, etiquetas): `window.print` → impresión de Android (también guarda PDF).
  - Descargas (planilla, clientes): se bajan con la sesión y quedan en Descargas, con Abrir/Compartir.
  - Cartel propio si la tienda no responde (sin internet o PC de la tienda apagada).
- Tráfico sin cifrar permitido solo para localhost/10.0.2.2 (pruebas), `res/xml/red.xml`.
- La versión de prueba (`assembleDebug`) se instala aparte como `.prueba` y permite inspeccionar la
  página con las herramientas de Chrome (`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>`).

## Probar
Copia de una tienda en el scratchpad con un usuario de prueba, servida en 127.0.0.1:50599, y
`adb reverse tcp:50599 tcp:50599`; en la app: Agregar una tienda → `http://localhost:50599`.

## Publicar una versión
1. Subir `versionCode` y `versionName` en `app/build.gradle.kts`.
2. `scripts/publicar.sh` (necesita `~/.android-keys/tokutienda.properties`, firma permanente).
   Las apps instaladas se actualizan solas desde la rama `actualizaciones` del repo
   `ledesmamatiasarispe/tiendasandroid` (tiene que ser público).

## Carga rápida de la caja (1.3, `Precarga.kt`)
- ZXing (`/vendor/zxing-0.23.0.min.js`, 362 KB) va dentro de la app (`app/src/main/assets`) y se
  sirve desde ahí. Si el motor cambia de versión de ZXing, copiar el nuevo y cambiar `Precarga.ZXING`.
- Al pedirse `/caja`, la app revisa en paralelo `tienda.css`, `panel.css`, `tienda-comun.js` y
  `lector-camara.js` con su ETag (304 = usa la copia guardada por tienda en `files/caja/`; 200 =
  guarda la nueva). Nunca usa una copia vieja si la tienda contesta. Si `caja.html` pasa a cargar
  otros archivos, agregarlos a `Precarga.ARCHIVOS`.
