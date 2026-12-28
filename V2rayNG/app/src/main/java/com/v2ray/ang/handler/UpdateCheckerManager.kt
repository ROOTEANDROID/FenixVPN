package com.v2ray.ang.handler

import android.os.Build
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.dto.GitHubRelease
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.extension.concatUrl
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object UpdateCheckerManager {
    /**
     * Checks the Cassanova releases (tags `build-N`) and reports an update when this edition's APK
     * in the newest release has a build number above [BuildConfig.CASSANOVA_BUILD]. The
     * pre-release switch is kept for compatibility; every Cassanova build counts.
     */
    /**
     * FenixVPN: consulta version.json del panel (lo escribe sign.sh al publicar un APK firmado)
     * y avisa si su número de build es mayor que [BuildConfig.CASSANOVA_BUILD].
     * Formato: {"build":5,"version":"1.0.4","notes":"…","url":"…universal…","url_arm64":"…"}
     */
    /** Dominios del panel: el de siempre y el eu.org de respaldo. */
    private val PANEL_HOSTS = listOf(AppConfig.FENIX_PANEL_URL, "https://fenixvpn.rooteandroid1.eu.org")

    private fun versionFile(): String = when {
        BuildConfig.SSH_ONLY -> "version-ssh.json"
        BuildConfig.LITE -> "version-lite.json"
        else -> "version.json"
    }

    /** APK de esta edición en el panel (para "Descargar en el navegador"). */
    fun browserApkUrl(): String {
        val arm64 = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
        val name = when {
            BuildConfig.SSH_ONLY -> "FenixVPN-SSH"
            BuildConfig.LITE -> "FenixVPN-Lite"
            else -> "FenixVPN"
        } + (if (arm64) "-arm64" else "") + ".apk"
        return "https://fenixvpn.rooteandroid1.eu.org/static/app/$name"
    }

    val userAgent: String get() = "FenixVPN/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})"

    /**
     * Baja [path] del panel probando, en orden: por el proxy local de la conexión activa (la app
     * queda fuera de su propio VPN, así que sin saldo lo directo no sale) y directo, en cada dominio.
     * Si todo falla, la excepción trae el motivo de cada intento.
     */
    fun fetchPanel(path: String): String {
        val port = LocalProxyClient.port()
        val errors = mutableListOf<String>()
        for (host in PANEL_HOSTS) {
            val routes: List<Int?> = if (port != null) listOf(port, null) else listOf(null)
            for (proxyPort in routes) {
                val route = if (proxyPort != null) "VPN" else "directo"
                try {
                    val b = okhttp3.OkHttpClient.Builder()
                        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                        .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    if (proxyPort != null) LocalProxyClient.useProxy(b, proxyPort)
                    val req = okhttp3.Request.Builder().url("$host$path").header("User-Agent", userAgent)
                        .header("Cache-Control", "no-cache").build()
                    b.build().newCall(req).execute().use { r ->
                        val text = r.body.string()
                        if (r.code != 200) throw IllegalStateException("HTTP ${r.code}")
                        if (!text.trimStart().startsWith("{")) throw IllegalStateException("respuesta no válida")
                        return text
                    }
                } catch (e: Exception) {
                    val msg = "$route ${host.removePrefix("https://").substringBefore('.')}: ${e.javaClass.simpleName}${e.message?.let { " " + it.take(80) } ?: ""}"
                    LogUtil.w(AppConfig.TAG, "FenixVPN update: $msg")
                    errors += msg
                }
            }
        }
        throw IllegalStateException(errors.joinToString("\n"))
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun checkForUpdate(includePreRelease: Boolean = false): CheckUpdateResult = withContext(Dispatchers.IO) {
        val response = fetchPanel("/static/app/${versionFile()}")
        val json = org.json.JSONObject(response)
        val latestNumber = json.optInt("build", 0)
        LogUtil.i(AppConfig.TAG, "Latest FenixVPN build: $latestNumber (current: ${BuildConfig.CASSANOVA_BUILD})")
        if (!isNewer(latestNumber, BuildConfig.CASSANOVA_BUILD)) {
            return@withContext CheckUpdateResult(hasUpdate = false)
        }
        val arm64 = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
        val download = json.optString("url_arm64").takeIf { arm64 && it.isNotBlank() }
            ?: json.optString("url").takeIf { it.isNotBlank() }
            ?: return@withContext CheckUpdateResult(hasUpdate = false)
        CheckUpdateResult(
            hasUpdate = true,
            latestVersion = json.optString("version").ifBlank { "build-$latestNumber" },
            releaseNotes = json.optString("notes").takeIf { it.isNotBlank() },
            downloadUrl = download,
            isPreRelease = false
        )
    }

    /** `build-12` → 12; null for any other tag. */
    fun buildNumber(tag: String): Int? {
        val t = tag.trim()
        return if (t.startsWith("build-")) t.removePrefix("build-").toIntOrNull() else null
    }

    /** The release with the highest build number, ignoring tags that are not `build-N`. */
    fun newestBuild(releases: List<GitHubRelease>): GitHubRelease? =
        releases.filter { buildNumber(it.tagName) != null }.maxByOrNull { buildNumber(it.tagName) ?: 0 }

    /** A local build without a number (0) never asks to update, so test builds are not nagged. */
    fun isNewer(latest: Int, current: Int): Boolean = current > 0 && latest > current

    /** `AmierVPN_Lite_1.1.0-b31_arm64-v8a.apk` → 31; null when the name has no `-bN_`. */
    fun assetBuildNumber(name: String): Int? =
        Regex("-b(\\d+)_").find(name)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * This edition's APK for the first supported ABI that has one, else its universal APK.
     * Amier VPN files are `AmierVPN_<version>…`, Lite files `AmierVPN_Lite_…`; other apps in the
     * same release (Amier Tether) never match.
     */
    fun assetFor(release: GitHubRelease, abis: List<String>, lite: Boolean = Edition.isLite): GitHubRelease.Asset? {
        val apks = release.assets.filter {
            val name = it.name
            name.endsWith(".apk", ignoreCase = true) && name.startsWith("FenixVPN_", ignoreCase = true) &&
                name.startsWith("FenixVPN_Lite_", ignoreCase = true) == lite
        }
        abis.forEach { abi ->
            apks.firstOrNull { it.name.contains(abi, ignoreCase = true) }?.let { return it }
        }
        return apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
    }

    /** Download URL of [assetFor]. */
    fun downloadUrlFor(release: GitHubRelease, abis: List<String>, lite: Boolean = Edition.isLite): String? =
        assetFor(release, abis, lite)?.browserDownloadUrl
}
