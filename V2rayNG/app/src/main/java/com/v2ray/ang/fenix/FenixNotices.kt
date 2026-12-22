package com.v2ray.ang.fenix

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * FenixVPN: avisos que el dueño manda desde el panel web (Notificaciones).
 * La app los consulta cada 15 minutos y al abrirse, y los muestra como notificación del teléfono.
 */
object FenixNotices {
    private const val KEY_LAST_ID = "fenix_notice_last_id"
    private const val CHANNEL_ID = "fenix_notices"
    private const val WORK_PERIODIC = "fenix_notices_periodic"
    private const val WORK_NOW = "fenix_notices_now"
    private const val MAX_PER_RUN = 3

    data class Notice(val id: Int, val title: String, val message: String, val link: String?)

    private fun token(): String = AppConfig.FENIX_SUB_URL.substringAfterLast('/')

    /** Programa la consulta periódica y una consulta inmediata. */
    fun schedule(context: Context) {
        try {
            val rw = RemoteWorkManager.getInstance(context)
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            rw.enqueueUniquePeriodicWork(
                WORK_PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<NoticeWorker>(if (com.v2ray.ang.BuildConfig.LITE) 60L else 15L, TimeUnit.MINUTES).setConstraints(constraints).build()
            )
            rw.enqueueUniqueWork(
                WORK_NOW,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<NoticeWorker>().setConstraints(constraints).build()
            )
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "FenixNotices: no se pudo programar", e)
        }
    }

    suspend fun fetch(): List<Notice> = withContext(Dispatchers.IO) {
        val url = "${AppConfig.FENIX_PANEL_URL}/api/fenix/notifications?limit=20&token=${token()}"
        val body = HttpUtil.getUrlContent(UrlContentRequest(url = url, timeout = 10000)) ?: return@withContext emptyList()
        val items = JSONObject(body).optJSONArray("items") ?: return@withContext emptyList()
        (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            Notice(
                id = o.optInt("id"),
                title = o.optString("title"),
                message = o.optString("message"),
                link = o.optString("link").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }

    /** Muestra los avisos nuevos. La primera vez solo muestra el más reciente. */
    suspend fun checkAndNotify(context: Context) {
        val notices = try {
            fetch()
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "FenixNotices: ${e.message}")
            return
        }
        if (notices.isEmpty()) return
        val lastId = MmkvManager.decodeSettingsString(KEY_LAST_ID)?.toIntOrNull() ?: 0
        val newest = notices.maxOf { it.id }
        val toShow = if (lastId == 0) {
            notices.filter { it.id == newest }
        } else {
            notices.filter { it.id > lastId }.sortedBy { it.id }.takeLast(MAX_PER_RUN)
        }
        if (newest > lastId) MmkvManager.encodeSettings(KEY_LAST_ID, newest.toString())
        toShow.forEach { show(context, it) }
    }

    private fun show(context: Context, n: Notice) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.fenix_notices_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val intent = n.link?.let { Intent(Intent.ACTION_VIEW, it.toUri()) }
            ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            context, n.id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(n.title.ifBlank { context.getString(R.string.app_name) })
            .setContentText(n.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(5000 + n.id, notification)
        } catch (e: SecurityException) {
            LogUtil.w(AppConfig.TAG, "FenixNotices: sin permiso de notificaciones")
        }
    }

    class NoticeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            checkAndNotify(applicationContext)
            return Result.success()
        }
    }
}
