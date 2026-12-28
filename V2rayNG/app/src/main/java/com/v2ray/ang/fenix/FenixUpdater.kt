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
            var error: String? = null
            val file = try {
                withContext(Dispatchers.IO) { download(app, url) }
            } catch (e: Exception) {
                error = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                null
            }
            progress = -1
            if (file == null) {
                // Muestra el motivo real y abre el navegador como respaldo.
                Toast.makeText(app, app.getString(R.string.fenix_update_failed_reason, error.orEmpty()), Toast.LENGTH_LONG).show()
                openInBrowser(app, url)
            } else {
                downloadedFile = file
                downloadedUrl = url
                install(context, file)
            }
        }
    }

    /** Abre la URL del APK en el navegador (respaldo si la descarga interna falla). */
    fun openInBrowser(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, url, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * La app está fuera de su propio VPN: sin saldo, una descarga directa no sale. Si hay una
     * conexión activa, se baja primero por su proxy local (HTTP de Xray en completa/Lite, SOCKS del
     * túnel SSH en la versión SSH, con DNS remoto) y, si eso falla, directo; sin conexión, directo.
     */
    private fun download(context: Context, url: String): File {
        val port = com.v2ray.ang.handler.LocalProxyClient.port()
        if (port == null) return download(context, url, null)
        return try {
            download(context, url, port)
        } catch (e: Exception) {
            com.v2ray.ang.util.LogUtil.w(com.v2ray.ang.AppConfig.TAG, "FenixVPN: descarga por proxy falló: ${e.message}")
            try {
                download(context, url, null)
            } catch (e2: Exception) {
                throw IllegalStateException("VPN: ${e.javaClass.simpleName} ${e.message.orEmpty()} · directo: ${e2.javaClass.simpleName} ${e2.message.orEmpty()}")
            }
        }
    }

    private fun download(context: Context, url: String, proxyPort: Int?): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val tmp = File(dir, "FenixVPN-update.part")
        val out = File(dir, "FenixVPN-update.apk")
        val builder = okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
        if (proxyPort != null) com.v2ray.ang.handler.LocalProxyClient.useProxy(builder, proxyPort)
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", com.v2ray.ang.handler.UpdateCheckerManager.userAgent).build()
        builder.build().newCall(req).execute().use { resp ->
            if (resp.code != 200) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body
            val total = body.contentLength()
            body.byteStream().use { input ->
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
            if (total > 0 && tmp.length() != total) throw IllegalStateException("incompleto")
        }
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
