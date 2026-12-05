package com.sosbeacon.evai

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.sin

/** The EV logo as six rings that each turn on their own (different speeds and directions) around a pulsing core. */
private data class Ring(val red: Boolean, val rx: Float, val ry: Float, val tilt: Float, val turnsPerSec: Float)

private val RINGS = listOf(
    Ring(true, 0.44f, 0.15f, 0f, 0.11f), Ring(false, 0.44f, 0.15f, 60f, -0.077f),
    Ring(true, 0.375f, 0.11f, 120f, 0.059f), Ring(false, 0.375f, 0.11f, 30f, -0.09f),
    Ring(true, 0.30f, 0.095f, 90f, 0.14f), Ring(false, 0.30f, 0.095f, 150f, 0.067f),
)

@Composable
fun SpinRings(size: Dp = 96.dp, modifier: Modifier = Modifier) {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                if (last != 0L) t += (now - last) / 1_000_000_000f
                last = now
            }
        }
    }
    val red = Color(0xFFFF4D5E)
    val blue = Color(0xFF4CC9F0)
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val c = Offset(this.size.width / 2, this.size.height / 2)
        for (r in RINGS) {
            val col = if (r.red) red else blue
            rotate(r.tilt + 360f * r.turnsPerSec * t, c) {
                drawOval(col, Offset(c.x - s * r.rx, c.y - s * r.ry), Size(s * r.rx * 2, s * r.ry * 2), style = Stroke(s * 0.018f))
                drawCircle(col, s * 0.028f, Offset(c.x + s * r.rx, c.y))
            }
        }
        drawCircle(Color(0xFFEAFFFF), s * 0.07f * (0.85f + 0.15f * sin(t * 2.6f)), c)
    }
}
