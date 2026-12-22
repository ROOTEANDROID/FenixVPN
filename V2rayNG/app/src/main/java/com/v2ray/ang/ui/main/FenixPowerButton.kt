package com.v2ray.ang.ui.main

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R

private val FenixPink = Color(0xFFD94FD8)
private val FenixViolet = Color(0xFF8B5CF6)
private val FenixNight = Color(0xFF1A1030)

/**
 * Botón de conexión con el fénix de FenixVPN: apagado se ve gris y quieto; conectado se enciende
 * en rosa/violeta con un anillo que gira (en la Lite el anillo queda quieto, para gastar menos).
 */
@Composable
internal fun FenixPowerButton(
    running: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    maxDiameter: Dp = 230.dp,
) {
    // Se adapta a la pantalla: como mucho 230 dp, 62 % del ancho y 30 % del alto.
    val conf = LocalConfiguration.current
    val diameter = minOf(maxDiameter, (conf.screenWidthDp * 0.62f).dp, (conf.screenHeightDp * 0.30f).dp).coerceAtLeast(140.dp)
    val label = stringResource(if (running) R.string.acc_stop else R.string.acc_start)
    val stateLabel = stringResource(if (running) R.string.home_protected else R.string.home_not_protected)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val view = LocalView.current
    val press by animateFloatAsState(if (pressed) 0.94f else 1f, tween(110), label = "fxPress")
    val on by animateFloatAsState(if (running) 1f else 0f, tween(450), label = "fxOn")
    val lite = com.v2ray.ang.handler.Edition.isLite
    val angle = if (running && !lite) {
        val t = rememberInfiniteTransition(label = "fxRing")
        t.animateFloat(0f, 360f, infiniteRepeatable(tween(4000, easing = LinearEasing), RepeatMode.Restart), label = "fxAngle").value
    } else 0f
    val glow = if (running && !lite) {
        val t = rememberInfiniteTransition(label = "fxGlow")
        t.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "fxGlowA").value
    } else 0.8f

    LaunchedEffect(pressed) { if (pressed) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    val was = remember { booleanArrayOf(running) }
    LaunchedEffect(running) {
        if (running && !was[0]) {
            view.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
            )
        }
        was[0] = running
    }

    // Gris cuando está apagado, color pleno cuando conecta.
    val saturation = ColorMatrix().apply { setToSaturation(0.15f + 0.85f * on) }

    Box(
        modifier = modifier
            .size(diameter)
            .scale(press)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics {
                contentDescription = label
                stateDescription = stateLabel
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f
            // Halo
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(FenixPink.copy(alpha = 0.45f * on * glow), FenixViolet.copy(alpha = 0.18f * on), Color.Transparent),
                    center = center, radius = r,
                ),
                radius = r,
            )
            // Disco
            drawCircle(
                brush = Brush.radialGradient(listOf(Color(0xFF2B1747), FenixNight), center = center - Offset(0f, r * 0.2f), radius = r * 0.9f),
                radius = r * 0.82f,
            )
            // Anillo
            val ringW = r * 0.05f
            rotate(angle) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        listOf(
                            lerpColor(Color(0xFF4A3A63), FenixPink, on),
                            lerpColor(Color(0xFF2E2342), FenixViolet, on),
                            lerpColor(Color(0xFF4A3A63), FenixPink, on),
                        ),
                        center = center,
                    ),
                    radius = r * 0.82f,
                    style = Stroke(width = ringW),
                )
            }
        }
        Image(
            painter = painterResource(R.drawable.fenix_power),
            contentDescription = null,
            colorFilter = ColorFilter.colorMatrix(saturation),
            alpha = 0.55f + 0.45f * on,
            modifier = Modifier.size(diameter * 0.62f),
        )
    }
}

private fun lerpColor(a: Color, b: Color, t: Float) = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)
