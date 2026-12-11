package com.matias.tokutienda

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Una tienda que se maneja desde la app. [nombreAuto] = el nombre lo puso la app leyendo la
 * tienda (se actualiza solo); si la persona lo escribió a mano, se respeta.
 */
class Tienda(
    val id: String,
    var nombre: String,
    var direccion: String,
    var nombreAuto: Boolean,
) {
    val host: String get() = Uri.parse(direccion).host ?: ""
    val panel: String get() = "$direccion/admin.html"

    fun aJson() = JSONObject().put("id", id).put("nombre", nombre).put("direccion", direccion)
        .put("nombreAuto", nombreAuto)
}

/** Tiendas guardadas en el teléfono (preferencias "tiendas"). */
class Tiendas(private val ctx: Context) {
    val lista = mutableListOf<Tienda>()
    private fun prefs() = ctx.getSharedPreferences("tiendas", Context.MODE_PRIVATE)

    init {
        val txt = prefs().getString("lista", null)
        if (txt == null) {
            // Primera vez: las tiendas que ya existen, para no tener que escribir la dirección.
            lista += Tienda(nuevoId(), "TOKU53", "https://mat.tailb99f08.ts.net:8443", true)
            lista += Tienda(nuevoId(), "El Estanque Café", "https://desktop-cg8tfjb.tailb99f08.ts.net", true)
            lista += Tienda(nuevoId(), "Toku43", "https://desktop-urcn62r.tailb99f08.ts.net", true)
            guardar()
        } else {
            val a = JSONArray(txt)
            for (i in 0 until a.length()) {
                val j = a.getJSONObject(i)
                lista += Tienda(j.getString("id"), j.getString("nombre"), j.getString("direccion"),
                    j.optBoolean("nombreAuto", false))
            }
        }
    }

    var ultima: String?
        get() = prefs().getString("ultima", null)
        set(v) { prefs().edit().putString("ultima", v).apply() }

    fun buscar(id: String?) = lista.firstOrNull { it.id == id }

    fun guardar() {
        val a = JSONArray()
        lista.forEach { a.put(it.aJson()) }
        prefs().edit().putString("lista", a.toString()).apply()
    }

    companion object {
        fun nuevoId() = UUID.randomUUID().toString()

        /**
         * Acepta lo que la persona escriba ("mitienda.com", "https://mitienda.com/admin.html", …)
         * y devuelve solo el comienzo: "https://mitienda.com". null si no parece una dirección.
         */
        fun normalizar(texto: String): String? {
            var t = texto.trim().replace(" ", "")
            if (t.isEmpty()) return null
            if (!t.startsWith("http://") && !t.startsWith("https://")) t = "https://$t"
            val u = Uri.parse(t)
            val host = u.host ?: return null
            if (!host.contains('.') && host != "localhost") return null
            val puerto = if (u.port != -1) ":${u.port}" else ""
            return "${u.scheme}://$host$puerto"
        }
    }
}
