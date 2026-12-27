package com.v2ray.ang.fenix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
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
    val scope = rememberCoroutineScope()
    val refresh: () -> Unit = {
        scope.launch {
            val creds = FenixExpiry.uiCredentials()
            val fresh = if (creds != null) withContext(Dispatchers.IO) { FenixExpiry.check(creds.first, creds.second) } else null
            info = fresh ?: FenixExpiry.cached()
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
    Card(
        modifier = modifier.fillMaxWidth().clickable { refresh() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, color = color, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
            if (detail != null) Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (i.error == null) {
                Text(
                    stringResource(R.string.fenix_expiry_footer, i.user, i.limit),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
