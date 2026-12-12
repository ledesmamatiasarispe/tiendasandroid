package com.matias.tokutienda

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Para que la caja abra más rápido.
 *
 * - El lector de códigos por cámara (ZXing, 362 KB) viene dentro de la app: no se baja nunca.
 *   Su nombre lleva la versión, así que el archivo de una versión no cambia.
 * - Los archivos de diseño y funciones de la caja: apenas se pide /caja, la app los revisa todos a
 *   la vez (sin esperar a que llegue la página) y guarda una copia por tienda. Si no cambiaron
 *   (la tienda contesta 304, sin mandarlos de nuevo) usa la copia; si cambiaron, baja el nuevo.
 *   Nunca se usa una copia vieja si la tienda contesta. Si no contesta, se usa la copia.
 *
 * Se llama desde shouldInterceptRequest (hilo de la vista web, no el principal).
 */
class Precarga(private val ctx: Context) {
    private class Copia(val datos: ByteArray, val tipo: String)

    private val hilos = Executors.newFixedThreadPool(4)
    private val pendientes = ConcurrentHashMap<String, Future<Copia?>>()

    /** Llamar cuando la vista web pide la caja: empieza a revisar los archivos en paralelo. */
    fun empezar(origen: String) {
        for (ruta in ARCHIVOS) pendientes[origen + ruta] = hilos.submit<Copia?> { revisar(origen, ruta) }
    }

    /** Respuesta para la vista web, o null para que la pida ella como siempre. */
    fun responder(u: Uri): WebResourceResponse? {
        if (u.query != null) return null
        val ruta = u.path ?: return null
        if (ruta == ZXING) {
            return respuesta(ctx.assets.open(ZXING.substringAfterLast('/')).use { it.readBytes() },
                "application/javascript", "public, max-age=31536000, immutable")
        }
        if (ruta !in ARCHIVOS) return null
        val origen = "${u.scheme}://${u.authority}"
        val f = pendientes.remove(origen + ruta) ?: hilos.submit<Copia?> { revisar(origen, ruta) }
        val c = try { f.get(20, TimeUnit.SECONDS) } catch (e: Exception) { null } ?: return null
        return respuesta(c.datos, c.tipo, "no-store")
    }

    private fun respuesta(datos: ByteArray, tipo: String, cache: String) =
        WebResourceResponse(tipo, "utf-8", 200, "OK", mapOf("Cache-Control" to cache), ByteArrayInputStream(datos))

    private fun revisar(origen: String, ruta: String): Copia? {
        val dir = File(ctx.filesDir, "caja/" + huella(origen)).apply { mkdirs() }
        val nombre = ruta.substringAfterLast('/')
        val archivo = File(dir, nombre)
        val marca = File(dir, "$nombre.etag")
        val tipo = if (nombre.endsWith(".css")) "text/css" else "application/javascript"
        val local = { if (archivo.exists()) Copia(archivo.readBytes(), tipo) else null }
        return try {
            val con = URL(origen + ruta).openConnection() as HttpURLConnection
            con.connectTimeout = 10000; con.readTimeout = 15000
            if (archivo.exists() && marca.exists()) con.setRequestProperty("If-None-Match", marca.readText())
            try {
                when (con.responseCode) {
                    304 -> local()
                    200 -> {
                        val datos = con.inputStream.use { it.readBytes() }
                        val tmp = File(dir, "$nombre.tmp")
                        tmp.writeBytes(datos); tmp.renameTo(archivo)
                        val etag = con.getHeaderField("ETag")
                        if (etag != null) marca.writeText(etag) else marca.delete()
                        Copia(datos, tipo)
                    }
                    else -> null   // que la vista web lo pida y muestre lo que pase
                }
            } finally { con.disconnect() }
        } catch (e: Exception) {
            local()   // sin conexión: la copia (la página igual va a avisar si la tienda no responde)
        }
    }

    private fun huella(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }.take(16)

    companion object {
        const val ZXING = "/vendor/zxing-0.23.0.min.js"
        /** Lo que carga /caja (ver frontend/caja.html del motor). */
        val ARCHIVOS = setOf("/static/tienda.css", "/static/panel.css", "/static/tienda-comun.js", "/static/lector-camara.js")
    }
}
