package com.v2ray.ang.fenix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Inicio: cuánto le queda a la cuenta SSH ("Te quedan 3 días · vence el 03/01/2027 a las 21:00"). */
@Composable
fun FenixExpiryCard(running: Boolean, modifier: Modifier = Modifier) {
    var info by remember { mutableStateOf(FenixExpiry.cached()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val refresh: () -> Unit = {
        scope.launch {
            busy = true
            val creds = FenixExpiry.uiCredentials()
            val fresh = if (creds != null) withContext(Dispatchers.IO) { FenixExpiry.check(creds.first, creds.second) } else null
            info = fresh ?: FenixExpiry.cached()
            busy = false
            Toast.makeText(context, if (fresh != null) R.string.fenix_expiry_refreshed else R.string.fenix_expiry_refresh_failed, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(running) {
        if (running) {
            // Al conectar, el servicio consulta con la cuenta real del perfil; tomamos su resultado.
            repeat(4) {
                delay(5_000)
                FenixExpiry.cached()?.let { info = it }
            }
        } else {
            refresh()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    val i = info ?: return
    val green = Color(0xFF22C55E)
    val orange = Color(0xFFF59E0B)
    val red = Color(0xFFEF4444)

    val (title, color, detail) = when {
        i.error != null -> Triple(stringResource(R.string.fenix_expiry_error, i.user), red, i.error)
        i.cutoffMillis == null -> Triple(stringResource(R.string.fenix_expiry_unlimited), green, null)
        else -> {
            val left = i.cutoffMillis - now
            val when_ = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(i.cutoffMillis)) to
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(i.cutoffMillis))
            val dateText = stringResource(R.string.fenix_expiry_date, when_.first, when_.second)
            when {
                left <= 0 -> Triple(stringResource(R.string.fenix_expiry_expired), red, dateText)
                left < 86_400_000L -> {
                    val h = (left / 3_600_000L).toInt()
                    val m = ((left / 60_000L) % 60).toInt()
                    Triple(stringResource(R.string.fenix_expiry_hours, h, m), orange, dateText + "\n" + stringResource(R.string.fenix_expiry_warning))
                }
                else -> {
                    val d = (left / 86_400_000L).toInt()
                    Triple(pluralStringResource(R.plurals.fenix_expiry_days, d, d), if (d <= 2) orange else green, dateText)
                }
            }
        }
    }
    if (menu) {
        val expText = i.cutoffMillis?.let {
            SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(it))
        }
        val renew: (Int) -> Unit = { days ->
            menu = false
            val period = context.getString(if (days == 7) R.string.fenix_renew_week_text else R.string.fenix_renew_month_text)
            val msg = context.getString(R.string.fenix_renew_message, i.user, period) +
                (expText?.let { " " + context.getString(R.string.fenix_renew_message_exp, it) } ?: "")
            openWhatsApp(context, msg)
        }
        AlertDialog(
            onDismissRequest = { menu = false },
            title = { Text(stringResource(R.string.fenix_renew_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (expText != null) Text(stringResource(R.string.fenix_renew_current, i.user, expText), fontSize = 13.sp)
                    Button(onClick = { renew(7) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fenix_renew_week)) }
                    Button(onClick = { renew(30) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.fenix_renew_month)) }
                    OutlinedButton(enabled = !busy, onClick = { menu = false; refresh() }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.fenix_expiry_refresh))
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { menu = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    Card(
        modifier = modifier.fillMaxWidth().clickable { menu = true },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, color = color, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
            if (detail != null) Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (i.error == null) {
                Text(
                    stringResource(R.string.fenix_expiry_footer, i.user, pluralStringResource(R.plurals.fenix_expiry_connections, i.limit, i.limit)),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private const val RENEW_PHONE = "5493855374826"

/** Abre WhatsApp (o WhatsApp Business) con el mensaje; si no está, wa.me en el navegador. */
private fun openWhatsApp(context: android.content.Context, message: String) {
    val url = "https://wa.me/$RENEW_PHONE?text=" + Uri.encode(message)
    for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
        }
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        Toast.makeText(context, url, Toast.LENGTH_LONG).show()
    }
}
