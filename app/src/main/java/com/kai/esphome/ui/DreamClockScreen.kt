package com.kai.esphome.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Calendar
import androidx.compose.ui.graphics.Path
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val ClockPurple = Color(0xFF3D1860)
private val ClockRed = Color(0xFFE53935)
private val ClockGold = Color(0xFFFFD600)

@Composable
fun DreamClockScreen(onDismiss: () -> Unit, inverted: Boolean = false) {
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(16) // ~60fps for smooth sweep
            tick = System.currentTimeMillis()
        }
    }

    val calendar = remember(tick) { Calendar.getInstance() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawClock(calendar, inverted)
        }
    }
}

private fun DrawScope.drawClock(calendar: Calendar, inverted: Boolean) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val clockSize = min(size.width, size.height) * 0.85f
    val radius = clockSize / 2f

    val hours = calendar.get(Calendar.HOUR)
    val minutes = calendar.get(Calendar.MINUTE)
    val seconds = calendar.get(Calendar.SECOND)
    val millis = calendar.get(Calendar.MILLISECOND)
    val smoothSeconds = seconds + millis / 1000f
    val day = calendar.get(Calendar.DAY_OF_MONTH)
    val hour24 = calendar.get(Calendar.HOUR_OF_DAY)

    // Direction: 1.0 for normal, -1.0 for counter-clockwise
    val dir = if (inverted) -1.0 else 1.0

    // Greeting based on time of day
    val greeting = when (hour24) {
        in 5..11 -> "GOOD MORNING"
        in 12..17 -> "GOOD AFTERNOON"
        in 18..21 -> "GOOD EVENING"
        else -> "GOOD NIGHT"
    }

    // Clock face gradient (dark center with subtle purple glow)
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(ClockPurple, Color.Black),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )

    // Outer ring
    drawCircle(
        color = Color.White.copy(alpha = 0.08f),
        radius = radius,
        center = center,
        style = Stroke(width = 2f),
    )

    // Inner ring
    drawCircle(
        color = Color.White.copy(alpha = 0.05f),
        radius = radius * 0.78f,
        center = center,
        style = Stroke(width = 1f),
    )

    // Hour tick marks
    for (i in 0 until 12) {
        val angle = Math.toRadians((i * 30.0 * dir) - 90.0)
        val innerR = radius * 0.82f
        val outerR = radius * 0.88f
        drawLine(
            color = Color.White.copy(alpha = 0.5f),
            start = Offset(
                center.x + cos(angle).toFloat() * innerR,
                center.y + sin(angle).toFloat() * innerR,
            ),
            end = Offset(
                center.x + cos(angle).toFloat() * outerR,
                center.y + sin(angle).toFloat() * outerR,
            ),
            strokeWidth = if (i % 3 == 0) 3f else 1.5f,
            cap = StrokeCap.Round,
        )
    }

    // Large hour numbers (12, 3, 6, 9)
    val paint = android.graphics.Paint().apply {
        color = android.graphics.Color.WHITE
        textAlign = android.graphics.Paint.Align.CENTER
        isAntiAlias = true
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.ITALIC)
    }

    val numberRadius = radius * 1.08f
    val numberSize = radius * 0.18f
    paint.textSize = numberSize

    val hourNumbers = mapOf(0 to "12", 3 to "3", 6 to "6", 9 to "9")
    for ((hour, text) in hourNumbers) {
        val angle = Math.toRadians((hour * 30.0 * dir) - 90.0)
        val x = center.x + cos(angle).toFloat() * numberRadius
        val y = center.y + sin(angle).toFloat() * numberRadius
        val metrics = paint.fontMetrics
        val textY = y - (metrics.ascent + metrics.descent) / 2f
        drawContext.canvas.nativeCanvas.drawText(text, x, textY, paint)
    }

    // Greeting text
    paint.textSize = radius * 0.08f
    paint.color = android.graphics.Color.WHITE
    paint.letterSpacing = 0.15f
    paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    drawContext.canvas.nativeCanvas.drawText(
        greeting, center.x, center.y - radius * 0.28f, paint
    )

    // Subtitle
    paint.textSize = radius * 0.06f
    paint.color = android.graphics.Color.rgb(229, 57, 53) // red
    paint.letterSpacing = 0.05f
    paint.typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.ITALIC)
    drawContext.canvas.nativeCanvas.drawText(
        "Chronometer", center.x, center.y - radius * 0.18f, paint
    )

    // Date bubble (near 4 o'clock position)
    val dateAngle = Math.toRadians((120.0 * dir) - 90.0) // ~4 o'clock (or ~8 when inverted)
    val dateCx = center.x + cos(dateAngle).toFloat() * radius * 0.45f
    val dateCy = center.y + sin(dateAngle).toFloat() * radius * 0.45f
    val dateBubbleR = radius * 0.08f

    drawCircle(
        color = Color.White.copy(alpha = 0.1f),
        radius = dateBubbleR,
        center = Offset(dateCx, dateCy),
    )
    drawCircle(
        color = Color.White.copy(alpha = 0.2f),
        radius = dateBubbleR,
        center = Offset(dateCx, dateCy),
        style = Stroke(width = 1f),
    )

    paint.textSize = dateBubbleR * 1.1f
    paint.color = android.graphics.Color.WHITE
    paint.letterSpacing = 0f
    paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    val dateMetrics = paint.fontMetrics
    drawContext.canvas.nativeCanvas.drawText(
        day.toString(), dateCx, dateCy - (dateMetrics.ascent + dateMetrics.descent) / 2f, paint
    )

    // Hour hand — tapered needle
    val hourAngle = Math.toRadians(((hours + minutes / 60.0) * 30.0 * dir) - 90.0)
    drawNeedleHand(center, hourAngle, radius * 0.48f, radius * 0.08f, baseWidth = 14f, Color.White)

    // Minute hand — tapered needle (thinner, longer)
    val minuteAngle = Math.toRadians(((minutes + seconds / 60.0) * 6.0 * dir) - 90.0)
    drawNeedleHand(center, minuteAngle, radius * 0.7f, radius * 0.08f, baseWidth = 10f, Color.White)

    // Second hand — smooth sweep needle with counterweight
    val secondAngle = Math.toRadians((smoothSeconds * 6.0 * dir) - 90.0)
    val secPerp = secondAngle + Math.PI / 2
    // Tail (counterweight)
    drawNeedleHand(center, secondAngle + Math.PI, radius * 0.18f, 0f, baseWidth = 4f, ClockRed)
    // Main needle
    drawLine(
        color = ClockRed,
        start = center,
        end = Offset(
            center.x + cos(secondAngle).toFloat() * radius * 0.78f,
            center.y + sin(secondAngle).toFloat() * radius * 0.78f,
        ),
        strokeWidth = 2f,
        cap = StrokeCap.Round,
    )
    // Counterweight circle
    val cwCenter = Offset(
        center.x - cos(secondAngle).toFloat() * radius * 0.12f,
        center.y - sin(secondAngle).toFloat() * radius * 0.12f,
    )
    drawCircle(color = ClockRed, radius = 5f, center = cwCenter)

    // Center pivot dot
    drawCircle(
        color = Color.White,
        radius = 5f,
        center = center,
    )
    drawCircle(
        color = Color.Black,
        radius = 2f,
        center = center,
    )

    // Weather/time indicator — positioned between center and 6 o'clock
    val indicatorY = center.y + radius * 0.35f
    val indicatorCenter = Offset(center.x, indicatorY)
    val indicatorSize = radius * 0.06f

    if (hour24 in 6..19) {
        // Daytime: sun
        drawCircle(
            color = ClockGold,
            radius = indicatorSize,
            center = indicatorCenter,
        )
        // Sun rays
        for (i in 0 until 8) {
            val rayAngle = Math.toRadians(i * 45.0)
            val innerR = indicatorSize * 1.5f
            val outerR = indicatorSize * 2.2f
            drawLine(
                color = ClockGold.copy(alpha = 0.7f),
                start = Offset(
                    indicatorCenter.x + cos(rayAngle).toFloat() * innerR,
                    indicatorCenter.y + sin(rayAngle).toFloat() * innerR,
                ),
                end = Offset(
                    indicatorCenter.x + cos(rayAngle).toFloat() * outerR,
                    indicatorCenter.y + sin(rayAngle).toFloat() * outerR,
                ),
                strokeWidth = 2f,
                cap = StrokeCap.Round,
            )
        }
    } else {
        // Nighttime: crescent moon using canvas clip subtraction
        val moonR = indicatorSize * 1.2f
        val cutR = indicatorSize * 1.0f
        val cutX = indicatorCenter.x + indicatorSize * 0.7f
        val cutY = indicatorCenter.y - indicatorSize * 0.3f
        val moonClip = android.graphics.Path().apply {
            addCircle(indicatorCenter.x, indicatorCenter.y, moonR, android.graphics.Path.Direction.CW)
        }
        val cutClip = android.graphics.Path().apply {
            addCircle(cutX, cutY, cutR, android.graphics.Path.Direction.CW)
        }
        drawContext.canvas.nativeCanvas.apply {
            save()
            clipPath(moonClip)
            clipPath(cutClip, android.graphics.Region.Op.DIFFERENCE)
            drawCircle(
                indicatorCenter.x, indicatorCenter.y, moonR,
                android.graphics.Paint().apply {
                    color = android.graphics.Color.parseColor("#FFCCCCDD")
                    isAntiAlias = true
                }
            )
            restore()
        }
    }
}

/**
 * Draws a tapered needle hand — wide at the base, tapering to a sharp point.
 */
private fun DrawScope.drawNeedleHand(
    center: Offset,
    angle: Double,
    length: Float,
    tailLength: Float,
    baseWidth: Float,
    color: Color,
) {
    val perpAngle = angle + Math.PI / 2

    // Tip (sharp point)
    val tip = Offset(
        center.x + cos(angle).toFloat() * length,
        center.y + sin(angle).toFloat() * length,
    )

    // Base left and right (wide end near center)
    val halfBase = baseWidth / 2f
    val baseLeft = Offset(
        center.x + cos(perpAngle).toFloat() * halfBase,
        center.y + sin(perpAngle).toFloat() * halfBase,
    )
    val baseRight = Offset(
        center.x - cos(perpAngle).toFloat() * halfBase,
        center.y - sin(perpAngle).toFloat() * halfBase,
    )

    // Tail (short extension behind center)
    val tail = Offset(
        center.x - cos(angle).toFloat() * tailLength,
        center.y - sin(angle).toFloat() * tailLength,
    )

    val path = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(baseLeft.x, baseLeft.y)
        lineTo(tail.x, tail.y)
        lineTo(baseRight.x, baseRight.y)
        close()
    }

    drawPath(path = path, color = color)
}
