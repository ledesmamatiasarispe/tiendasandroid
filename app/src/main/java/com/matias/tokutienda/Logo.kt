package com.matias.tokutienda

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * El logo de cada tienda (lo lee de /api/settings de la tienda) para:
 *  - el acceso directo en la pantalla de inicio que abre esa caja ("Agregar a la pantalla de inicio"),
 *  - los accesos al mantener apretado el ícono de la app,
 *  - la tarjeta de la app en "apps abiertas" (logo, nombre y color de la tienda).
 * Android no deja cambiar el ícono propio de la app por una imagen bajada: por eso el acceso directo.
 * Se guarda en filesDir/logos/<id>.png (ya armado como ícono) y el color en las preferencias.
 */
class Logo(private val ctx: Context) {
    private val carpeta = File(ctx.filesDir, "logos").apply { mkdirs() }
    private fun prefs() = ctx.getSharedPreferences("logos", Context.MODE_PRIVATE)

    private fun archivo(t: Tienda) = File(carpeta, "${t.id}.png")

    /** Logo ya armado (cuadrado, con el color de la tienda de fondo), o null si todavía no se bajó. */
    fun icono(t: Tienda): Bitmap? = archivo(t).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    fun color(t: Tienda): Int = prefs().getInt("color:${t.id}", Color.parseColor("#163A5C"))

    /** Baja el logo y el color de la tienda (en segundo plano). true si cambió algo. */
    fun actualizar(t: Tienda): Boolean {
        val s = try { JSONObject(leer("${t.direccion}/api/settings").toString(Charsets.UTF_8)) } catch (e: Exception) { return false }
        val color = try { Color.parseColor(s.optString("color_principal")) } catch (e: Exception) { Color.parseColor("#163A5C") }
        val ruta = s.optString("store_logo_url").trim()
        val clave = "$ruta|$color"
        if (prefs().getString("clave:${t.id}", null) == clave && (ruta.isEmpty() || archivo(t).exists())) return false
        if (ruta.isEmpty()) {
            archivo(t).delete()
        } else {
            val url = if (ruta.startsWith("http")) ruta else t.direccion + (if (ruta.startsWith("/")) ruta else "/$ruta")
            val logo = try { decodificar(leer(url)) } catch (e: Exception) { null } ?: return false
            val armado = armar(logo, color)
            archivo(t).outputStream().use { armado.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        prefs().edit().putString("clave:${t.id}", clave).putInt("color:${t.id}", color).apply()
        return true
    }

    fun borrar(t: Tienda) {
        archivo(t).delete()
        prefs().edit().remove("clave:${t.id}").remove("color:${t.id}").apply()
        ctx.getSystemService(ShortcutManager::class.java)?.let { sm ->
            sm.removeDynamicShortcuts(listOf(t.id))
            sm.disableShortcuts(listOf(t.id), "Esta tienda ya no está en la app")
        }
    }

    // ------------------------------------------------------------------ accesos directos

    private fun acceso(t: Tienda): ShortcutInfo {
        val abrir = Intent(ctx, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(MainActivity.EXTRA_TIENDA, t.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val bmp = icono(t)
        val icon = if (bmp != null) Icon.createWithAdaptiveBitmap(bmp) else Icon.createWithResource(ctx, R.drawable.ic_launcher)
        return ShortcutInfo.Builder(ctx, t.id)
            .setShortLabel(t.nombre.take(24))
            .setLongLabel("Caja de ${t.nombre}".take(40))
            .setIcon(icon)
            .setIntent(abrir)
            .build()
    }

    /** Pide al teléfono poner el acceso en la pantalla de inicio (el teléfono pregunta). */
    fun pedirAccesoEnInicio(t: Tienda): Boolean {
        val sm = ctx.getSystemService(ShortcutManager::class.java) ?: return false
        if (!sm.isRequestPinShortcutSupported) return false
        return try { sm.requestPinShortcut(acceso(t), null) } catch (e: Exception) { false }
    }

    /** Accesos al mantener apretado el ícono de la app, y los ya puestos en inicio al día (logo/nombre). */
    fun refrescarAccesos(lista: List<Tienda>) {
        val sm = ctx.getSystemService(ShortcutManager::class.java) ?: return
        try {
            val accesos = lista.take(sm.maxShortcutCountPerActivity.coerceAtMost(4)).map { acceso(it) }
            sm.dynamicShortcuts = accesos
            val puestos = sm.pinnedShortcuts.map { it.id }.toSet()
            val actualizar = lista.filter { it.id in puestos }.map { acceso(it) }
            if (actualizar.isNotEmpty()) sm.updateShortcuts(actualizar)
        } catch (e: Exception) { /* límite de cambios por minuto: se reintenta la próxima vez */ }
    }

    /** Logo, nombre y color de la tienda en la pantalla de apps abiertas. */
    fun ponerEnRecientes(a: Activity, t: Tienda) {
        val bmp = icono(t)
        val color = color(t) or 0xFF000000.toInt()
        @Suppress("DEPRECATION")
        a.setTaskDescription(if (Build.VERSION.SDK_INT >= 28 && bmp == null)
            ActivityManager.TaskDescription(t.nombre, R.drawable.ic_launcher, color)
        else ActivityManager.TaskDescription(t.nombre, bmp, color))
    }

    // ------------------------------------------------------------------ ayudas

    private fun leer(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 20000
        try {
            if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    /** Decodifica achicando de entrada (algunos logos son enormes). */
    private fun decodificar(datos: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(datos, 0, datos.size, o)
        if (o.outWidth <= 0) return null
        var muestra = 1
        while (maxOf(o.outWidth, o.outHeight) / (muestra * 2) >= LADO) muestra *= 2
        return BitmapFactory.decodeByteArray(datos, 0, datos.size, BitmapFactory.Options().apply { inSampleSize = muestra })
    }

    /** Ícono adaptable: fondo del color de la tienda y el logo entero dentro de la zona segura (66 %). */
    private fun armar(logo: Bitmap, color: Int): Bitmap {
        val out = Bitmap.createBitmap(LADO, LADO, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(color or 0xFF000000.toInt())
        val zona = (LADO * 0.62f)
        val escala = zona / maxOf(logo.width, logo.height)
        val w = (logo.width * escala).toInt(); val h = (logo.height * escala).toInt()
        val x = (LADO - w) / 2; val y = (LADO - h) / 2
        c.drawBitmap(logo, null, Rect(x, y, x + w, y + h), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    companion object { private const val LADO = 432 }
}
