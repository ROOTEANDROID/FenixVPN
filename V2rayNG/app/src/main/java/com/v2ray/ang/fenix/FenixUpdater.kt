package com.v2ray.ang.fenix

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.v2ray.ang.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Descarga la actualización dentro de la app (sin navegador) y abre el instalador de Android.
 * Estado observable desde Compose: [progress] = -1 sin descarga, 0..100 descargando.
 */
object FenixUpdater {
    var progress by mutableStateOf(-1)
        private set
    private var downloadedFile: File? = null
    private var downloadedUrl: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val isDownloading: Boolean get() = progress >= 0

    fun start(context: Context, url: String) {
        if (isDownloading) return
        val app = context.applicationContext
        val ready = downloadedFile
        if (ready != null && ready.exists() && downloadedUrl == url) {
            install(context, ready)
            return
        }
        progress = 0
        scope.launch {
            val file = try {
                withContext(Dispatchers.IO) { download(app, url) }
            } catch (e: Exception) {
                null
            }
            progress = -1
            if (file == null) {
                Toast.makeText(app, R.string.fenix_update_failed, Toast.LENGTH_LONG).show()
            } else {
                downloadedFile = file
                downloadedUrl = url
                install(context, file)
            }
        }
    }

    /**
     * Primero directo; si falla (p. ej. datos sin saldo, la app queda fuera de su propio VPN),
     * por el SOCKS local de la conexión activa (Xray o el túnel SSH).
     */
    private fun download(context: Context, url: String): File = try {
        download(context, url, null)
    } catch (e: Exception) {
        val proxy = java.net.Proxy(
            java.net.Proxy.Type.SOCKS,
            java.net.InetSocketAddress(com.v2ray.ang.AppConfig.LOOPBACK, com.v2ray.ang.handler.SettingsManager.getSocksPort())
        )
        try {
            download(context, url, proxy)
        } catch (_: Exception) {
            throw e
        }
    }

    private fun download(context: Context, url: String, proxy: java.net.Proxy?): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val tmp = File(dir, "FenixVPN-update.part")
        val out = File(dir, "FenixVPN-update.apk")
        var current = url
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = ((if (proxy != null) URL(current).openConnection(proxy) else URL(current).openConnection()) as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 5) {
                current = URL(URL(current), conn.getHeaderField("Location")).toString()
                conn.disconnect()
                redirects++
                continue
            }
            if (code != 200) throw IllegalStateException("HTTP $code")
            break
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            tmp.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val p = ((done * 100) / total).toInt().coerceIn(0, 99)
                        if (p != last) {
                            last = p
                            scope.launch { progress = p }
                        }
                    }
                }
            }
        }
        conn.disconnect()
        if (total > 0 && tmp.length() != total) throw IllegalStateException("incompleto")
        if (!tmp.renameTo(out)) throw IllegalStateException("rename")
        return out
    }

    private fun install(context: Context, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, R.string.fenix_update_allow, Toast.LENGTH_LONG).show()
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { context.startActivity(i) } catch (_: Exception) {}
            return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".cache", file)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(i)
        } catch (_: Exception) {
            Toast.makeText(context, R.string.fenix_update_failed, Toast.LENGTH_LONG).show()
        }
    }
}
