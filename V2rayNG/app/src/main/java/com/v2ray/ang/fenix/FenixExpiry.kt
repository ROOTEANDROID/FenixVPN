package com.v2ray.ang.fenix

import com.v2ray.ang.AppConfig
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.ConfigLockManager
import com.v2ray.ang.handler.LocalProxyClient
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.LogUtil
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * FenixVPN: tiempo que le queda a la cuenta SSH. Consulta POST /api/fenix/account del panel con
 * usuario + contraseña (el panel busca el usuario en todas las VPS y valida la clave).
 * El resultado se guarda en MMKV (multiproceso): lo escribe la UI al abrir y el servicio al conectar
 * (que tiene la contraseña real aunque el perfil venga bloqueado), y la tarjeta de Inicio lo lee.
 */
object FenixExpiry {
    private const val KEY_CACHE = "fenix_expiry_cache"
    private const val URL = "${AppConfig.FENIX_PANEL_URL}/api/fenix/account"

    data class Info(
        val user: String,
        val expires: String?,
        val cutoffMillis: Long?,
        val limit: Int,
        val server: String,
        val checkedAt: Long,
        val error: String? = null,
    )

    @Volatile private var lastDaemonCheck = 0L
    @Volatile private var lastDaemonUser = ""

    fun cached(): Info? = try {
        MmkvManager.decodeSettingsString(KEY_CACHE)?.let { parse(JSONObject(it), it) }
    } catch (_: Exception) {
        null
    }

    /** Credenciales para la UI: las del perfil activo si no está bloqueado, si no las de "Tu cuenta". */
    fun uiCredentials(): Pair<String, String>? {
        val guid = MmkvManager.getSelectServer()
        val p = guid?.let { MmkvManager.decodeServerConfig(it) }
        if (p != null && p.configType == EConfigType.SSH && !ConfigLockManager.isLocked(p) &&
            !p.username.isNullOrBlank() && !p.password.isNullOrEmpty()
        ) return p.username!!.trim() to p.password!!
        val u = FenixAccount.user()
        val pw = FenixAccount.pass()
        return if (u.isNotBlank() && pw.isNotEmpty()) u to pw else null
    }

    /** Llamado por el servicio al conectar por SSH (como mucho cada 10 min por usuario). */
    fun checkFromService(user: String, pass: String) {
        if (user.isBlank() || pass.isEmpty()) return
        val now = System.currentTimeMillis()
        if (user == lastDaemonUser && now - lastDaemonCheck < 10 * 60_000) return
        lastDaemonUser = user
        lastDaemonCheck = now
        Thread {
            try {
                Thread.sleep(1500) // deja que el túnel quede listo (sin saldo se consulta por él)
                check(user, pass)
            } catch (_: Exception) {
            }
        }.start()
    }

    /** Consulta el panel (directo y, si falla, por el proxy local de la conexión). Bloqueante. */
    fun check(user: String, pass: String): Info? {
        val body = JSONObject().put("user", user).put("pass", pass).toString()
        val text = request(body, null) ?: proxy()?.let { request(body, it) } ?: return null
        return try {
            val json = JSONObject(text)
            if (json.optBoolean("ok")) {
                val info = parse(json, text) ?: return null
                MmkvManager.encodeSettings(KEY_CACHE, json.put("checked_at", System.currentTimeMillis()).toString())
                info
            } else {
                val err = json.optString("error").ifBlank { "Error" }
                val info = Info(user, null, null, 0, "", System.currentTimeMillis(), err)
                // Clave incorrecta: no dejar a la vista el vencimiento de otra cuenta.
                if (text.contains("incorrect")) {
                    MmkvManager.encodeSettings(
                        KEY_CACHE,
                        JSONObject().put("ok", false).put("user", user).put("error", err)
                            .put("checked_at", System.currentTimeMillis()).toString()
                    )
                }
                info
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun proxy(): Proxy? {
        val port = LocalProxyClient.port() ?: return null
        val socks = SettingsManager.getSocksPort()
        return if (port == socks) Proxy(Proxy.Type.SOCKS, InetSocketAddress(AppConfig.LOOPBACK, socks))
        else Proxy(Proxy.Type.HTTP, InetSocketAddress(AppConfig.LOOPBACK, port))
    }

    private fun request(body: String, proxy: Proxy?): String? = try {
        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .apply { if (proxy != null) proxy(proxy) }
            .build()
        val req = Request.Builder().url(URL)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { r ->
            val t = r.body?.string()
            // 400/401/429 traen JSON con el motivo; un 5xx o vacío se trata como sin conexión.
            if (r.code >= 500 || t.isNullOrBlank() || !t.trimStart().startsWith("{")) null else t
        }
    } catch (e: Exception) {
        LogUtil.w(AppConfig.TAG, "FenixVPN: consulta de vencimiento falló (${if (proxy == null) "directo" else "proxy"}): ${e.message}")
        null
    }

    private fun parse(json: JSONObject, raw: String): Info? {
        val checked = json.optLong("checked_at", System.currentTimeMillis())
        if (!json.optBoolean("ok")) {
            return Info(json.optString("user"), null, null, 0, "", checked, json.optString("error").ifBlank { "Error" })
        }
        val cutoff = json.optString("cutoff_utc").takeIf { it.isNotBlank() && it != "null" }?.let {
            try {
                java.time.Instant.parse(it).toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
        return Info(
            user = json.optString("user"),
            expires = json.optString("expires").takeIf { it.isNotBlank() && it != "null" },
            cutoffMillis = cutoff,
            limit = json.optInt("limit", 1),
            server = json.optString("server"),
            checkedAt = checked,
        )
    }
}
