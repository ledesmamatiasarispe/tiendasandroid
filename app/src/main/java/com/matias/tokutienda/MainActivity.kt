package com.matias.tokutienda

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * TokuTienda: la caja de las tiendas, dentro de una app (desde la 1.2 solo la caja).
 * Muestra la página /caja de la tienda elegida en una vista web propia (sin navegador) y
 * agrega lo que una vista web sola no trae: elegir fotos o sacarlas con la cámara, el lector de
 * códigos de barras, bajar planillas, imprimir tickets y etiquetas, y abrir WhatsApp o Mercado
 * Pago en su app.
 */
class MainActivity : ComponentActivity() {

    private lateinit var tiendas: Tiendas
    private lateinit var precarga: Precarga
    private lateinit var logos: Logo
    private lateinit var raiz: FrameLayout
    private lateinit var web: WebView
    private lateinit var panel: LinearLayout
    private lateinit var progreso: ProgressBar
    private lateinit var error: LinearLayout
    private lateinit var errorTexto: TextView

    /** Tienda abierta en la vista web (null si todavía no se abrió ninguna). */
    private var actual: Tienda? = null
    private var enPanel = false
    private var limpiarHistorial = false

    /**
     * Se corre al empezar cada página, antes que sus programas:
     * - Saca el lector de códigos que trae la vista web de Android, porque cierra la app (pide
     *   Google Play Services en el manifiesto). Así la caja usa ZXing, el lector que trae la
     *   tienda (el mismo que en iPhone).
     * - "Decir en voz alta" (caja y consultar precios): la vista web no habla, así que la voz de
     *   la página se pasa a la voz del teléfono.
     */
    private val AL_EMPEZAR = """
        try { delete window.BarcodeDetector; } catch (e) {}
        if (window.TokuTiendaApp && !window.__vozApp) {
          window.__vozApp = true;
          window.SpeechSynthesisUtterance = function (texto) {
            this.text = texto || ""; this.lang = ""; this.rate = 1; this.pitch = 1; this.volume = 1;
          };
          var voz = {
            speaking: false, pending: false, paused: false,
            speak: function (u) { TokuTiendaApp.hablar(String(u.text || ""), String(u.lang || ""), Number(u.rate) || 1); },
            cancel: function () { TokuTiendaApp.callar(); },
            pause: function () {}, resume: function () {},
            getVoices: function () { return []; },
            addEventListener: function () {}, removeEventListener: function () {}
          };
          try { Object.defineProperty(window, "speechSynthesis", { value: voz, configurable: true }); }
          catch (e) { window.speechSynthesis = voz; }
        }
    """.trimIndent()

    private val AZUL = Color.parseColor("#1F4E79")
    private val AZUL_OSCURO = Color.parseColor("#163A5C")
    private val CELESTE = Color.parseColor("#EAF1F8")
    private val GRIS = Color.parseColor("#555555")

    // ---------------------------------------------------------------- permisos y archivos

    /** Qué hacer cuando la persona contesta si deja usar la cámara. */
    private var trasPermisoCamara: ((Boolean) -> Unit)? = null
    private val permisoCamara = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val f = trasPermisoCamara; trasPermisoCamara = null; f?.invoke(ok)
    }

    private var callbackArchivos: ValueCallback<Array<Uri>>? = null
    private var fotoArchivo: File? = null
    private var fotoUri: Uri? = null
    private val elegirArchivo = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val cb = callbackArchivos ?: return@registerForActivityResult
        callbackArchivos = null
        var res: Array<Uri>? = null
        if (r.resultCode == RESULT_OK) {
            val datos = r.data
            val clip = datos?.clipData
            res = when {
                clip != null && clip.itemCount > 0 -> Array(clip.itemCount) { clip.getItemAt(it).uri }
                datos?.data != null -> arrayOf(datos.data!!)
                // La cámara no devuelve nada: la foto quedó en el archivo que le pasamos.
                fotoUri != null && (fotoArchivo?.length() ?: 0) > 0 -> arrayOf(fotoUri!!)
                else -> null
            }
        }
        cb.onReceiveValue(res)
    }

    private fun tieneCamara() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- inicio

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tiendas = Tiendas(this)
        precarga = Precarga(this)
        logos = Logo(this)
        raiz = FrameLayout(this).apply { fitsSystemWindows = true; setBackgroundColor(AZUL_OSCURO) }
        setContentView(raiz)
        armarPanel()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = atras()
        })
        // Al iniciar: la tienda elegida para abrir directo; si hay una sola, esa; si no, la lista.
        // Si se entró por el acceso directo de una tienda (pantalla de inicio), esa.
        val inicio = tiendas.buscar(intent?.getStringExtra(EXTRA_TIENDA))
            ?: tiendas.buscar(tiendas.fija) ?: tiendas.lista.singleOrNull()
        if (inicio != null) abrir(inicio) else mostrarTiendas()
        Thread { logos.refrescarAccesos(tiendas.lista) }.start()
        revisarActualizacion()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tiendas.buscar(intent.getStringExtra(EXTRA_TIENDA))?.let { abrir(it) }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        web.onPause()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onDestroy() {
        tts?.shutdown()
        web.destroy()
        super.onDestroy()
    }

    private fun atras() {
        if (!enPanel) {
            finish()
        } else if (error.visibility != View.VISIBLE && web.canGoBack()) {
            web.goBack()
        } else {
            // Sin barra arriba: Atrás desde el comienzo del panel lleva a la lista de tiendas.
            mostrarTiendas()
        }
    }

    // ---------------------------------------------------------------- ayudas de diseño

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    private fun texto(s: CharSequence, tam: Float = 17f, negrita: Boolean = false, color: Int = Color.BLACK) =
        TextView(this).apply {
            text = s; textSize = tam; setTextColor(color)
            if (negrita) setTypeface(typeface, Typeface.BOLD)
        }

    private fun boton(s: String, principal: Boolean = true, alTocar: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 16f
        setTextColor(if (principal) Color.WHITE else AZUL)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            if (principal) setColor(AZUL) else { setColor(Color.WHITE); setStroke(dp(2), AZUL) }
        }
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { alTocar() }
    }

    private fun conMargen(v: View, arriba: Int = 0, abajo: Int = 10): View {
        v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(arriba); bottomMargin = dp(abajo) }
        return v
    }

    /** Para TalkBack: marca el texto como título, así se puede saltar de título en título. */
    private fun View.titular() { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }

    private fun aviso(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- panel (vista web)

    @SuppressLint("SetJavaScriptEnabled")
    private fun armarPanel() {
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true)
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }

        // Sin barra propia: la tienda ocupa toda la pantalla.
        val cuerpo = FrameLayout(this)
        web = WebView(this)
        cuerpo.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Cartel cuando la tienda no abre (sin internet o la computadora de la tienda apagada).
        error = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE); setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        errorTexto = texto("", 18f).apply { gravity = Gravity.CENTER }
        error.addView(conMargen(errorTexto, abajo = 20))
        error.addView(conMargen(boton("Reintentar") { recargar() }))
        error.addView(conMargen(boton("Elegir otra tienda", false) { mostrarTiendas() }))
        cuerpo.addView(error, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Rayita de "cargando", encima de la página.
        progreso = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        cuerpo.addView(progreso, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP))
        panel.addView(cuerpo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        CookieManager.getInstance().setAcceptCookie(true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            setSupportMultipleWindows(false)   // "Ver tienda" (pestaña nueva) se abre acá mismo
            builtInZoomControls = true
            displayZoomControls = false
            // Respeta el tamaño de letra elegido en el teléfono.
            textZoom = (resources.configuration.fontScale * 100).toInt()
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = "$userAgentString TokuTiendaApp/${Updater.nombreActual(this@MainActivity)}"
        }
        web.addJavascriptInterface(Puente(), "TokuTiendaApp")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, AL_EMPEZAR, setOf("*"))
        }
        web.webViewClient = Cliente()
        web.webChromeClient = Cromo()
        web.setDownloadListener { url, agente, disposicion, tipo, _ -> descargar(url, agente, disposicion, tipo) }
    }

    private fun mostrarPanel() {
        enPanel = true
        raiz.removeAllViews()
        raiz.addView(panel)
    }

    private fun abrir(t: Tienda) {
        tiendas.ultima = t.id
        mostrarPanel()
        // Logo y color de la tienda en "apps abiertas"; se revisa si la tienda cambió el logo.
        logos.ponerEnRecientes(this, t)
        Thread {
            if (logos.actualizar(t)) {
                runOnUiThread { if (actual?.id == t.id) logos.ponerEnRecientes(this, t) }
                logos.refrescarAccesos(tiendas.lista)
            }
        }.start()
        if (actual?.id == t.id && actual?.direccion == t.direccion && error.visibility != View.VISIBLE) return
        actual = t
        error.visibility = View.GONE
        limpiarHistorial = true
        web.loadUrl(t.panel)
    }

    private fun recargar() {
        val t = actual ?: return mostrarTiendas()
        error.visibility = View.GONE
        if (web.url.isNullOrEmpty() || web.url == "about:blank") web.loadUrl(t.panel) else web.reload()
    }

    private fun mostrarError(msg: String) {
        errorTexto.text = msg
        error.visibility = View.VISIBLE
        errorTexto.announceForAccessibility(msg)
    }

    private fun esDeLaTienda(u: Uri?): Boolean {
        val t = actual ?: return false
        return u != null && (u.scheme == "https" || u.scheme == "http") && u.host == t.host
    }

    /** Lo que la caja puede abrir: la caja misma y los pedidos y archivos que usa. */
    private fun esDeLaCaja(u: Uri): Boolean {
        val p = u.path ?: ""
        return p == "/caja" || p == "/panel/caja" || p.startsWith("/api/") || p.startsWith("/static/")
    }

    /** Enlaces que no son de la tienda (WhatsApp, Mercado Pago, mapas, teléfono…): en su app. */
    private fun abrirAfuera(u: Uri) {
        try {
            val i = if (u.scheme == "intent") Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME)
            else Intent(Intent.ACTION_VIEW, u)
            i.addCategory(Intent.CATEGORY_BROWSABLE)
            i.component = null; i.selector = null
            startActivity(i)
        } catch (e: Exception) {
            aviso("No hay ninguna app para abrir ese enlace.")
        }
    }

    private inner class Cliente : WebViewClient() {
        /** Para que la caja cargue más rápido (ver Precarga). */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val u = request.url
            if (request.method != "GET" || !esDeLaTienda(u)) return null
            if (request.isForMainFrame) {
                if (u.path == "/caja") precarga.empezar("${u.scheme}://${u.authority}")
                return null
            }
            return precarga.responder(u)
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url
            if (esDeLaTienda(u)) {
                // Solo la caja: el resto del panel y la tienda no se abren desde la app.
                if (esDeLaCaja(u)) return false
                aviso("Esta app es solo para la caja. El resto de la tienda se maneja desde la computadora.")
                return true
            }
            abrirAfuera(u)
            return true
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (limpiarHistorial) { view.clearHistory(); limpiarHistorial = false }
            if (!esDeLaTienda(Uri.parse(url ?: ""))) return
            view.evaluateJavascript(AL_EMPEZAR, null)   // por si el teléfono no soporta correrlo al empezar
            // Esconder "Ir al panel" de la caja (en la app solo está la caja). Se esconde y no se
            // borra: la caja lo usa al entrar y sin él se traba.
            view.evaluateJavascript("""(function(){if(document.getElementById('app-solo-caja'))return;
              var s=document.createElement('style');s.id='app-solo-caja';
              s.textContent='#enlace-panel{display:none !important}';document.head.appendChild(s);})()""", null)
            // Imprimir (tickets de la caja, etiquetas) con la impresión de Android.
            view.evaluateJavascript("window.print = function () { TokuTiendaApp.imprimir(document.title || ''); };", null)
            // El nombre de la tienda, para la barra y la lista.
            view.evaluateJavascript("(window.TIENDA_SETTINGS || {}).store_name || ''") { r -> nombreLeido(r) }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
            if (!request.isForMainFrame) return
            mostrarError("No se pudo abrir ${actual?.nombre ?: "la tienda"}.\n\n" +
                "Revisá que el teléfono tenga internet. Si tiene, puede que la computadora de la tienda esté apagada.")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, resp: WebResourceResponse) {
            if (!request.isForMainFrame) return
            if (resp.statusCode == 404) {
                mostrarError("${actual?.nombre ?: "Esta tienda"} todavía no tiene la caja.\n\n" +
                    "Hay que actualizar el sistema de la tienda en su computadora.")
                return
            }
            if (resp.statusCode < 500) return
            mostrarError("${actual?.nombre ?: "La tienda"} no responde en este momento.\n\n" +
                "Puede que la computadora de la tienda esté apagada o reiniciándose. Probá de nuevo en un rato.")
        }
    }

    private fun nombreLeido(resultado: String?) {
        val json = resultado ?: "null"
        val nombre = try { JSONArray("[" + json + "]").optString(0, "").trim() } catch (e: Exception) { "" }
        val t = actual ?: return
        if (nombre.isEmpty() || !t.nombreAuto || nombre == t.nombre) return
        t.nombre = nombre
        tiendas.guardar()
        logos.ponerEnRecientes(this, t)
        Thread { logos.refrescarAccesos(tiendas.lista) }.start()   // el acceso con el nombre real
    }

    private inner class Cromo : WebChromeClient() {
        override fun onProgressChanged(view: WebView, p: Int) {
            progreso.progress = p
            progreso.visibility = if (p in 1..99) View.VISIBLE else View.GONE
        }

        /** Lector de códigos de barras de la caja y de "Consultar precios". */
        override fun onPermissionRequest(request: PermissionRequest) {
            runOnUiThread {
                val video = request.resources.filter { it == PermissionRequest.RESOURCE_VIDEO_CAPTURE }
                if (video.isEmpty() || !esDeLaTienda(request.origin)) { request.deny(); return@runOnUiThread }
                if (tieneCamara()) request.grant(video.toTypedArray())
                else {
                    trasPermisoCamara = { ok -> if (ok) request.grant(video.toTypedArray()) else {
                        request.deny(); aviso("Sin permiso para la cámara no se pueden leer códigos.") } }
                    permisoCamara.launch(Manifest.permission.CAMERA)
                }
            }
        }

        /** Elegir fotos de productos, el logo o la planilla. */
        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            callbackArchivos?.onReceiveValue(null)
            callbackArchivos = cb
            val tipos = tiposAceptados(params.acceptTypes)
            val esImagen = tipos.isNotEmpty() && tipos.all { it.startsWith("image/") }
            val varios = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
            val hayCamara = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
            // "Sacar foto" (capture=) abre la cámara directo; "Elegir de la galería", el selector.
            val soloCamara = esImagen && hayCamara && params.isCaptureEnabled
            if (esImagen && hayCamara && !tieneCamara()) {
                trasPermisoCamara = { ok -> abrirSelector(tipos, varios, ok, soloCamara && ok) }
                permisoCamara.launch(Manifest.permission.CAMERA)
            } else {
                abrirSelector(tipos, varios, esImagen && hayCamara, soloCamara)
            }
            return true
        }
    }

    /** Pasa lo que dice accept= (".xlsx", imágenes, …) a tipos de Android. */
    private fun tiposAceptados(accept: Array<String>?): List<String> =
        (accept ?: emptyArray()).flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            .mapNotNull { if (it.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.drop(1)) else it }
            .distinct()

    private fun abrirSelector(tipos: List<String>, varios: Boolean, conCamara: Boolean, soloCamara: Boolean = false) {
        val elegir = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (tipos.size == 1) tipos[0] else "*/*"
            if (tipos.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, tipos.toTypedArray())
            if (varios) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        val chooser = Intent.createChooser(elegir, if (conCamara) "Elegir foto o sacar una" else "Elegir archivo")
        fotoArchivo = null; fotoUri = null
        if (conCamara && tieneCamara()) {
            val dir = File(cacheDir, "fotos").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val f = File(dir, "foto-${System.currentTimeMillis()}.jpg")
            val u = FileProvider.getUriForFile(this, "$packageName.archivos", f)
            fotoArchivo = f; fotoUri = u
            val camara = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, u)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (soloCamara) {
                try { elegirArchivo.launch(camara); return } catch (e: ActivityNotFoundException) { /* sigue con el selector */ }
            }
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camara))
        }
        try {
            elegirArchivo.launch(chooser)
        } catch (e: ActivityNotFoundException) {
            callbackArchivos?.onReceiveValue(null); callbackArchivos = null
            aviso("No hay ninguna app para elegir archivos.")
        }
    }

    // ---------------------------------------------------------------- imprimir y descargar

    private inner class Puente {
        @JavascriptInterface
        fun hablar(texto: String, idioma: String, velocidad: Double) {
            runOnUiThread { if (esDeLaTienda(Uri.parse(web.url ?: ""))) hablar(texto, idioma, velocidad.toFloat()) }
        }

        @JavascriptInterface
        fun callar() { runOnUiThread { tts?.stop() } }

        @JavascriptInterface
        fun imprimir(nombre: String) {
            runOnUiThread {
                if (!esDeLaTienda(Uri.parse(web.url ?: ""))) return@runOnUiThread
                val pm = getSystemService(PrintManager::class.java)
                val trabajo = nombre.ifBlank { actual?.nombre ?: "Tienda" }
                pm.print(trabajo, web.createPrintDocumentAdapter(trabajo), PrintAttributes.Builder().build())
            }
        }
    }

    // Voz del teléfono para "Decir en voz alta".
    private var tts: TextToSpeech? = null
    private var ttsListo = false
    private var porDecir: Triple<String, String, Float>? = null

    private fun hablar(texto: String, idioma: String, velocidad: Float) {
        if (texto.isBlank()) return
        if (!ttsListo) {
            porDecir = Triple(texto, idioma, velocidad)
            if (tts == null) tts = TextToSpeech(this) { estado ->
                ttsListo = estado == TextToSpeech.SUCCESS
                val p = porDecir; porDecir = null
                if (ttsListo && p != null) hablar(p.first, p.second, p.third)
                if (!ttsListo) {
                    tts?.shutdown(); tts = null   // se reintenta la próxima vez
                    aviso("Para leer en voz alta falta instalar una voz: Ajustes, Accesibilidad, Texto a voz.")
                }
            }
            return
        }
        val t = tts ?: return
        val pedido = Locale.forLanguageTag(idioma.ifBlank { "es-AR" })
        if (t.setLanguage(pedido) < TextToSpeech.LANG_AVAILABLE) t.setLanguage(Locale("es"))
        t.setSpeechRate(velocidad.coerceIn(0.5f, 2f))
        t.speak(texto, TextToSpeech.QUEUE_FLUSH, null, "tienda")
    }

    /** Planillas del panel (clientes, productos): se guardan en Descargas y se ofrecen para abrir. */
    private fun descargar(url: String, agente: String?, disposicion: String?, tipo: String?) {
        val u = Uri.parse(url)
        if (!esDeLaTienda(u)) { abrirAfuera(u); return }
        val nombre = URLUtil.guessFileName(url, disposicion, tipo)
        aviso("Bajando $nombre…")
        Thread {
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
                agente?.let { c.setRequestProperty("User-Agent", it) }
                c.connectTimeout = 20_000; c.readTimeout = 60_000
                if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                val mime = (c.contentType ?: tipo ?: "application/octet-stream").substringBefore(';').trim()
                val destino: Uri
                if (Build.VERSION.SDK_INT >= 29) {
                    val valores = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, nombre)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    destino = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores)
                        ?: throw IllegalStateException("sin lugar")
                    contentResolver.openOutputStream(destino)!!.use { o -> c.inputStream.use { it.copyTo(o) } }
                } else {
                    val dir = File(cacheDir, "descargas").apply { mkdirs() }
                    val f = File(dir, nombre)
                    f.outputStream().use { o -> c.inputStream.use { it.copyTo(o) } }
                    destino = FileProvider.getUriForFile(this, "$packageName.archivos", f)
                }
                c.disconnect()
                runOnUiThread { descargado(nombre, destino, mime) }
            } catch (e: Exception) {
                runOnUiThread { aviso("No se pudo bajar $nombre.") }
            }
        }.start()
    }

    private fun descargado(nombre: String, uri: Uri, mime: String) {
        val donde = if (Build.VERSION.SDK_INT >= 29) "Quedó guardado en la carpeta Descargas del teléfono." else ""
        AlertDialog.Builder(this).setTitle("Archivo bajado")
            .setMessage("$nombre\n\n$donde")
            .setPositiveButton("Abrir") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (e: ActivityNotFoundException) { aviso("No hay ninguna app para abrir ese archivo.") }
            }
            .setNeutralButton("Compartir") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime)
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartir"))
            }
            .setNegativeButton("Listo", null).show()
    }

    // ---------------------------------------------------------------- lista de tiendas

    private fun mostrarTiendas() {
        enPanel = false
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(24)) }
        col.addView(conMargen(texto("TokuTienda", 26f, true, AZUL_OSCURO).apply { titular() }, abajo = 4))
        col.addView(conMargen(texto("Elegí la tienda donde vas a cobrar: se abre su caja. Desde la caja, el botón Atrás del teléfono vuelve a esta lista.", 16f, color = GRIS), abajo = 16))

        if (tiendas.lista.isEmpty()) col.addView(conMargen(texto("Todavía no hay tiendas. Agregá una con el botón de abajo.", 16f)))
        for (t in tiendas.lista) {
            val tarjeta = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(CELESTE)
                    if (t.id == actual?.id) setStroke(dp(2), AZUL)
                }
            }
            val abrirla = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true; isFocusable = true
                contentDescription = "Abrir ${t.nombre}" + if (t.id == actual?.id) ", abierta ahora" else ""
                setOnClickListener { abrir(t) }
                addView(texto(t.nombre, 19f, true, AZUL_OSCURO))
                addView(texto(t.direccion.removePrefix("https://"), 14f, color = GRIS))
            }
            tarjeta.addView(abrirla)
            val fila = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            fila.addView(boton("Abrir") { abrir(t) }.apply { contentDescription = "Abrir ${t.nombre}" },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            fila.addView(boton("Cambiar", false) { editar(t) }.apply { contentDescription = "Cambiar o borrar ${t.nombre}" },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tarjeta.addView(fila)
            tarjeta.addView(CheckBox(this).apply {
                text = "Abrir esta tienda directo al iniciar la app"
                textSize = 15f; setTextColor(AZUL_OSCURO)
                isChecked = tiendas.fija == t.id
                setOnCheckedChangeListener { _, marcado ->
                    if (marcado) tiendas.fija = t.id else if (tiendas.fija == t.id) tiendas.fija = null
                    mostrarTiendas()   // desmarca la que estaba elegida antes
                    if (marcado) ofrecerAcceso(t)
                }
            })
            tarjeta.addView(conMargen(boton("Poner en la pantalla de inicio", false) { accesoEnInicio(t) }.apply {
                contentDescription = "Poner ${t.nombre} en la pantalla de inicio, con el logo de la tienda"
            }, arriba = 4, abajo = 0))
            col.addView(conMargen(tarjeta, abajo = 12))
        }
        col.addView(conMargen(boton("Agregar una tienda") { editar(null) }, arriba = 4, abajo = 28))

        col.addView(conMargen(texto("Actualizaciones de la app", 18f, true, AZUL_OSCURO).apply { titular() }, abajo = 4))
        col.addView(conMargen(texto("Versión ${Updater.nombreActual(this)}. La app se actualiza sola cuando hay una versión nueva.", 15f, color = GRIS)))
        if (!Updater.puedeInstalar(this)) {
            col.addView(conMargen(boton("Permitir actualizaciones automáticas", false) {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            }))
        }
        col.addView(conMargen(boton("Buscar actualizaciones", false) { buscarActualizacion() }))

        raiz.removeAllViews()
        raiz.addView(ScrollView(this).apply { setBackgroundColor(Color.WHITE); addView(col) })
    }

    /** Agregar (t = null) o cambiar una tienda. */
    private fun editar(t: Tienda?) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        col.addView(texto("Dirección de la tienda", 15f, true))
        val dir = EditText(this).apply {
            setText(t?.direccion?.removePrefix("https://") ?: "")
            hint = "por ejemplo: mitienda.com"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            contentDescription = "Dirección de la tienda"
        }
        col.addView(dir)
        col.addView(texto("Nombre (si lo dejás vacío, se usa el de la tienda)", 15f, true).apply { setPadding(0, dp(12), 0, 0) })
        val nom = EditText(this).apply {
            setText(if (t != null && !t.nombreAuto) t.nombre else "")
            hint = t?.nombre ?: "Mi tienda"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            contentDescription = "Nombre de la tienda"
        }
        col.addView(nom)

        val d = AlertDialog.Builder(this)
            .setTitle(if (t == null) "Agregar una tienda" else "Cambiar ${t.nombre}")
            .setView(col)
            .setPositiveButton("Guardar", null)
            .setNegativeButton("Cancelar", null)
            .apply { if (t != null) setNeutralButton("Borrar") { _, _ -> borrar(t) } }
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val direccion = Tiendas.normalizar(dir.text.toString())
                if (direccion == null) { dir.error = "Escribí la dirección, por ejemplo mitienda.com"; dir.requestFocus(); return@setOnClickListener }
                val nombre = nom.text.toString().trim()
                if (t == null) {
                    val nueva = Tienda(Tiendas.nuevoId(), nombre.ifEmpty { Uri.parse(direccion).host ?: direccion }, direccion, nombre.isEmpty())
                    tiendas.lista += nueva
                    tiendas.guardar()
                    d.dismiss()
                    abrir(nueva)
                } else {
                    t.direccion = direccion
                    t.nombreAuto = nombre.isEmpty()
                    if (nombre.isNotEmpty()) t.nombre = nombre
                    tiendas.guardar()
                    d.dismiss()
                    if (actual?.id == t.id) actual = null   // se vuelve a cargar al abrirla
                    Thread { logos.actualizar(t); logos.refrescarAccesos(tiendas.lista) }.start()
                    mostrarTiendas()
                }
            }
        }
        d.show()
    }

    /** Al elegir "abrir directo": ofrece el acceso con el logo de la tienda en la pantalla de inicio. */
    private fun ofrecerAcceso(t: Tienda) {
        AlertDialog.Builder(this).setTitle("Acceso con el logo de ${t.nombre}")
            .setMessage("¿Querés poner en la pantalla de inicio un acceso con el logo de ${t.nombre}? Abre su caja directo.")
            .setPositiveButton("Sí, ponerlo") { _, _ -> accesoEnInicio(t) }
            .setNegativeButton("Ahora no", null).show()
    }

    private fun accesoEnInicio(t: Tienda) {
        aviso("Preparando el acceso de ${t.nombre}…")
        Thread {
            logos.actualizar(t)
            runOnUiThread {
                if (!logos.pedirAccesoEnInicio(t))
                    aviso("Este teléfono no deja agregar accesos a la pantalla de inicio desde la app.")
            }
        }.start()
    }

    private fun borrar(t: Tienda) {
        AlertDialog.Builder(this).setTitle("Borrar ${t.nombre}")
            .setMessage("Se saca de la lista de este teléfono. La tienda no se toca: la podés volver a agregar cuando quieras.")
            .setPositiveButton("Borrar") { _, _ ->
                tiendas.lista.remove(t)
                tiendas.guardar()
                logos.borrar(t)
                if (actual?.id == t.id) { actual = null; web.loadUrl("about:blank") }
                if (tiendas.ultima == t.id) tiendas.ultima = null
                if (tiendas.fija == t.id) tiendas.fija = null
                aviso("Se sacó ${t.nombre} de la lista.")
                mostrarTiendas()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    // ---------------------------------------------------------------- actualizaciones de la app

    private fun revisarActualizacion() {
        Thread {
            val v = Updater.revisionRapida(this) ?: return@Thread
            runOnUiThread {
                AlertDialog.Builder(this).setTitle("Versión nueva")
                    .setMessage("Hay una versión nueva de TokuTienda (${v.nombre}). ¿Instalarla ahora?")
                    .setPositiveButton("Instalar") { _, _ -> instalar(v) }
                    .setNegativeButton("Después", null).show()
            }
        }.start()
    }

    private fun buscarActualizacion() {
        aviso("Buscando…")
        Thread {
            val (msg, v) = Updater.revisarAhora(this)
            runOnUiThread { aviso(msg); if (v != null) instalar(v) }
        }.start()
    }

    private fun instalar(v: Updater.Version) {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Thread {
            try { Updater.instalar(this, v) }
            catch (e: Exception) { runOnUiThread { aviso("No se pudo bajar la actualización.") } }
        }.start()
    }

    companion object {
        /** Id de la tienda que abre un acceso directo de la pantalla de inicio. */
        const val EXTRA_TIENDA = "tienda"
    }
}
