package com.v2ray.ang.fenix

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils

/**
 * FenixVPN: cuenta SSH del usuario (una sola para todos los servidores) y la suscripción
 * del panel FenixVPN, que trae las configuraciones que el dueño carga en la web.
 */
object FenixAccount {
    private const val KEY_USER = "fenix_ssh_user"
    private const val KEY_PASS = "fenix_ssh_pass"
    private const val KEY_SUB_ID = "fenix_sub_id"

    fun user(): String = MmkvManager.decodeSettingsString(KEY_USER).orEmpty()
    fun pass(): String = MmkvManager.decodeSettingsString(KEY_PASS).orEmpty()

    fun save(user: String, pass: String) {
        MmkvManager.encodeSettings(KEY_USER, user.trim())
        MmkvManager.encodeSettings(KEY_PASS, pass)
    }

    /** Crea (una sola vez) la suscripción del panel y devuelve su id. */
    fun ensureSubscription(): String {
        val saved = MmkvManager.decodeSettingsString(KEY_SUB_ID).orEmpty()
        if (saved.isNotEmpty() && MmkvManager.decodeSubscription(saved) != null) return saved
        MmkvManager.decodeSubscriptions().firstOrNull { it.subscription.url == AppConfig.FENIX_SUB_URL }?.let {
            MmkvManager.encodeSettings(KEY_SUB_ID, it.guid)
            return it.guid
        }
        val id = Utils.getUuid()
        MmkvManager.encodeSubscription(
            id,
            SubscriptionItem(
                remarks = "FenixVPN",
                url = AppConfig.FENIX_SUB_URL,
                autoUpdate = true,
                updateInterval = if (com.v2ray.ang.BuildConfig.LITE) 360 else 60,
            )
        )
        MmkvManager.encodeSettings(KEY_SUB_ID, id)
        return id
    }

    /**
     * Configs que vienen dentro del APK (assets/fenix_preload.txt, generado en cada build desde la
     * suscripción del panel, sin credenciales). Se cargan solo si el grupo del panel está vacío:
     * primer inicio o sin red. Después la suscripción las reemplaza al actualizar.
     */
    fun loadPreloadIfEmpty(context: android.content.Context): Boolean = try {
        val id = ensureSubscription()
        // Por ahora solo en FenixVPN SSH (pedido de Marcos 2027-01-01); completa y Lite después.
        if (!com.v2ray.ang.BuildConfig.SSH_ONLY || MmkvManager.decodeServerList(id).isNotEmpty()) {
            false
        } else {
            val text = context.assets.open("fenix_preload.txt").bufferedReader().use { it.readText() }.trim()
            text.isNotEmpty() && AngConfigManager.importBatchConfig(text, id, false).first > 0
        }
    } catch (e: Exception) {
        LogUtil.w(AppConfig.TAG, "FenixVPN: sin configs precargadas (${e.message})")
        false
    }

    /** Baja las configuraciones del panel. Devuelve true si trajo alguna. */
    fun updateFromPanel(): Boolean = try {
        val id = ensureSubscription()
        val item = MmkvManager.decodeSubscription(id) ?: return false
        AngConfigManager.updateConfigViaSub(SubscriptionCache(id, item)).successCount > 0
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "FenixVPN: no se pudo actualizar desde el panel", e)
        false
    }
}
