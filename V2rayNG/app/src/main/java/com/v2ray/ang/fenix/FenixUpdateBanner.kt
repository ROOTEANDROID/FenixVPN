package com.v2ray.ang.fenix

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.handler.UpdateCheckerManager

/** Aviso en Inicio cuando el panel tiene una versión nueva de la app, con botón para bajarla. */
@Composable
fun FenixUpdateBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var result by remember { mutableStateOf<CheckUpdateResult?>(null) }
    LaunchedEffect(Unit) {
        result = try {
            UpdateCheckerManager.checkForUpdate()
        } catch (_: Exception) {
            null
        }
    }
    val r = result ?: return
    if (!r.hasUpdate || r.downloadUrl == null) return
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.fenix_update_title), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(r.latestVersion.orEmpty(), fontSize = 12.sp)
            }
            val p = FenixUpdater.progress
            Button(enabled = p < 0, onClick = { FenixUpdater.start(context, r.downloadUrl) }) {
                Text(if (p >= 0) "$p%" else stringResource(R.string.fenix_update_button))
            }
        }
        if (FenixUpdater.progress >= 0) {
            LinearProgressIndicator(
                progress = { FenixUpdater.progress / 100f },
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
            )
        }
    }
}
