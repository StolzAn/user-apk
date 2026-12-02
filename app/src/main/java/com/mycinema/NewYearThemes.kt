package com.mycinema

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.random.Random
import kotlin.math.sin

/**
 * Темы оформления. Выбираются в окне «Оформление» (кнопка «Тема»).
 * По умолчанию — СНЕГОПАД. CLASSIC — обычный вид без новогодних украшений.
 */
enum class NyTheme(val title: String, val glyph: String, val subtitle: String) {
    SNOWFALL("Снегопад", "❄", "Тихий снегопад над зимним лесом, на ёлках мерцают огоньки"),
    AURORA("Северное сияние", "✦", "Переливы полярного неба над заснеженными холмами"),
    CLASSIC("Классика", "★", "Строгий тёмный вид без новогодних украшений");

    companion object {
        val Default = SNOWFALL
        fun fromName(name: String?): NyTheme = values().firstOrNull { it.name == name } ?: Default
    }
}

private val NyGold = Color(0xFFE0AE68)
private val NySnow = Color(0xFFF3F7FA)
private val NySnowShadow = Color(0xFFD5E2EC)

// ---------------------------------------------------------------------------------------------
// Общие вещи
// ---------------------------------------------------------------------------------------------

/** Таймер анимации в секундах. Ограничен по FPS, чтобы не грузить слабые ТВ. Читать только в draw. */
@Composable
internal fun rememberAnimTime(maxFps: Int = 30): State<Float> {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        val minStep = 1f / maxFps
        while (true) {
            withFrameNanos { now ->
                val s = (now - start) / 1_000_000_000f
                if (s - time.floatValue >= minStep) time.floatValue = s
            }
        }
    }
    return time
}

private class Flake(val x: Float, val y0: Float, val size: Float, val speed: Float, val sway: Float, val phase: Float)

private fun makeFlakes(n: Int, seed: Int, sizeMin: Float, sizeMax: Float, speedMin: Float, speedMax: Float): List<Flake> {
    val r = Random(seed)
    return List(n) {
        Flake(
            x = r.nextFloat(),
            y0 = r.nextFloat(),
            size = sizeMin + r.nextFloat() * (sizeMax - sizeMin),
            speed = speedMin + r.nextFloat() * (speedMax - speedMin),
            sway = 8f + r.nextFloat() * 26f,
            phase = r.nextFloat() * 6.28f
        )
    }
}

private fun DrawScope.drawFlakes(flakes: List<Flake>, t: Float, color: Color) {
    val w = size.width
    val h = size.height
    val pad = 12.dp.toPx()
    for (f in flakes) {
        val prog = (f.y0 + t * f.speed) % 1f
        val y = prog * (h + pad * 2) - pad
        val x = f.x * w + sin(t * 0.8f + f.phase) * f.sway.dp.toPx()
        drawCircle(color, f.size.dp.toPx(), Offset(x, y))
    }
}

private class Star(val x: Float, val y: Float, val r: Float, val phase: Float, val rate: Float)

private fun makeStars(n: Int, seed: Int, yMax: Float): List<Star> {
    val r = Random(seed)
    return List(n) {
        Star(r.nextFloat(), r.nextFloat() * yMax, 0.6f + r.nextFloat() * 1.3f, r.nextFloat() * 6.28f, 0.8f + r.nextFloat() * 2.2f)
    }
}

private fun DrawScope.drawStars(stars: List<Star>, t: Float, maxAlpha: Float = 0.9f) {
    val w = size.width
    val h = size.height
    for (s in stars) {
        val a = (0.2f + 0.8f * (0.5f + 0.5f * sin(t * s.rate + s.phase))) * maxAlpha
        drawCircle(Color.White.copy(alpha = a), s.r.dp.toPx(), Offset(s.x * w, s.y * h))
    }
}

private fun DrawScope.drawHills(back: Color, front: Color) {
    val w = size.width
    val h = size.height
    val base = h - 18.dp.toPx()
    val p1 = Path().apply {
        moveTo(0f, base + 8.dp.toPx())
        quadraticTo(w * 0.20f, base - 10.dp.toPx(), w * 0.42f, base + 4.dp.toPx())
        quadraticTo(w * 0.68f, base + 16.dp.toPx(), w * 0.88f, base - 4.dp.toPx())
        quadraticTo(w * 0.95f, base - 10.dp.toPx(), w, base + 2.dp.toPx())
        lineTo(w, h)
        lineTo(0f, h)
        close()
    }
    drawPath(p1, back)
    val p2 = Path().apply {
        moveTo(0f, base + 14.dp.toPx())
        quadraticTo(w * 0.28f, base + 24.dp.toPx(), w * 0.52f, base + 8.dp.toPx())
        quadraticTo(w * 0.78f, base - 6.dp.toPx(), w, base + 12.dp.toPx())
        lineTo(w, h)
        lineTo(0f, h)
        close()
    }
    drawPath(p2, front)
}

// ---------------------------------------------------------------------------------------------
// Точки входа
// ---------------------------------------------------------------------------------------------

/** Фон всего экрана. Для CLASSIC ничего не рисует. */
@Composable
internal fun NyBackground(theme: NyTheme, modifier: Modifier = Modifier) {
    when (theme) {
        NyTheme.AURORA -> AuroraBackground(modifier)
        NyTheme.SNOWFALL -> SnowfallBackground(modifier)
        NyTheme.CLASSIC -> Unit
    }
}

/** Небольшое статичное украшение верхнего края карточки (без анимации, чтобы не грузить сетку). */
@Composable
internal fun NyCardDecor(theme: NyTheme, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        when (theme) {
            NyTheme.AURORA -> drawRect(
                Brush.horizontalGradient(listOf(Color(0xFF2EE6A6), Color(0xFF38B6FF), Color(0xFFB36BFF))),
                size = Size(w, 3.dp.toPx()),
                alpha = 0.85f
            )
            NyTheme.SNOWFALL -> {
                val cap = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w, 0f)
                    lineTo(w, h * 0.55f)
                    quadraticTo(w * 0.82f, h * 0.95f, w * 0.62f, h * 0.50f)
                    quadraticTo(w * 0.42f, h * 0.15f, w * 0.22f, h * 0.68f)
                    quadraticTo(w * 0.10f, h * 0.92f, 0f, h * 0.48f)
                    close()
                }
                drawPath(cap, NySnow.copy(alpha = 0.92f))
            }
            NyTheme.CLASSIC -> Unit
        }
    }
}

// ---------------------------------------------------------------------------------------------
// 1. Северное сияние
// ---------------------------------------------------------------------------------------------

@Composable
private fun AuroraBackground(modifier: Modifier) {
    val time = rememberAnimTime()
    val stars = remember { makeStars(70, 11, 0.55f) }
    val flakes = remember { makeFlakes(30, 5, 1.0f, 2.2f, 0.025f, 0.06f) }
    Canvas(modifier = modifier) {
        val t = time.value
        drawRect(Brush.verticalGradient(listOf(Color(0xFF040F1F), Color(0xFF0A1D2E), Color(0xFF10090C))))
        drawStars(stars, t)
        drawAurora(t)
        drawShootingStar(t)
        drawHills(NySnowShadow.copy(alpha = 0.55f), NySnow.copy(alpha = 0.9f))
        drawFlakes(flakes, t, NySnow.copy(alpha = 0.55f))
    }
}

private fun DrawScope.drawAurora(t: Float) {
    val w = size.width
    val h = size.height
    val bands = listOf(
        Triple(0.20f, Color(0xFF2EE6A6), 0.0f),
        Triple(0.30f, Color(0xFF38B6FF), 1.9f),
        Triple(0.25f, Color(0xFFB36BFF), 3.4f)
    )
    val steps = 32
    val ys = FloatArray(steps + 1)
    for ((idx, b) in bands.withIndex()) {
        val baseY = h * b.first
        val amp = h * (0.045f + 0.012f * idx)
        val curtain = h * 0.20f
        for (i in 0..steps) {
            val fx = i / steps.toFloat()
            ys[i] = baseY +
                sin(fx * 5.2f + t * (0.30f + 0.08f * idx) + b.third) * amp +
                sin(fx * 11f - t * 0.55f + b.third) * amp * 0.35f
        }
        val path = Path().apply {
            moveTo(0f, ys[0] - curtain)
            for (i in 1..steps) lineTo(w * i / steps, ys[i] - curtain)
            for (i in steps downTo 0) lineTo(w * i / steps, ys[i])
            close()
        }
        val pulse = 0.30f + 0.10f * sin(t * 0.7f + b.third)
        drawPath(
            path,
            Brush.verticalGradient(
                listOf(b.second.copy(alpha = 0f), b.second.copy(alpha = pulse)),
                startY = baseY - curtain - amp,
                endY = baseY + amp
            )
        )
    }
}

private fun DrawScope.drawShootingStar(t: Float) {
    val p = (t % 11f) / 1.2f
    if (p in 0f..1f) {
        val head = Offset(size.width * (0.85f - 0.35f * p), size.height * (0.06f + 0.22f * p))
        val tail = Offset(head.x + 70.dp.toPx(), head.y - 30.dp.toPx())
        drawLine(Color.White.copy(alpha = (1f - p) * 0.9f), tail, head, 2.dp.toPx())
        drawCircle(Color.White.copy(alpha = 1f - p), 2.5.dp.toPx(), head)
    }
}

// ---------------------------------------------------------------------------------------------
// 2. Снегопад (три слоя снега, ёлки с мигающими огоньками)
// ---------------------------------------------------------------------------------------------

private class Pine(val x: Float, val hDp: Float, val phase: Float)

private fun makePines(n: Int, seed: Int): List<Pine> {
    val r = Random(seed)
    return List(n) { i -> Pine((i + 0.2f + r.nextFloat() * 0.6f) / n, 22f + r.nextFloat() * 14f, r.nextFloat() * 6.28f) }
}

private val PineLights = listOf(Color(0xFFFF4D4D), Color(0xFFE0AE68), Color(0xFF60A5FA), Color(0xFF4ADE80))

private fun DrawScope.drawPines(pines: List<Pine>, t: Float) {
    val w = size.width
    val ground = size.height - 10.dp.toPx()
    for ((i, p) in pines.withIndex()) {
        val cx = p.x * w
        val ph = p.hDp.dp.toPx()
        for (k in 0..2) {
            val topY = ground - ph + k * ph * 0.24f
            val botY = topY + ph * 0.42f
            val halfW = ph * (0.20f + 0.10f * k)
            val tri = Path().apply {
                moveTo(cx, topY)
                lineTo(cx - halfW, botY)
                lineTo(cx + halfW, botY)
                close()
            }
            drawPath(tri, Color(0xFF0E2A1C))
            val blink = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * 2.2f + p.phase + k * 1.3f))
            drawCircle(
                PineLights[(i + k) % PineLights.size].copy(alpha = blink),
                1.8.dp.toPx(),
                Offset(cx + (k - 1) * halfW * 0.45f, botY - 3.dp.toPx())
            )
        }
    }
}

@Composable
private fun SnowfallBackground(modifier: Modifier) {
    val time = rememberAnimTime()
    val far = remember { makeFlakes(30, 1, 0.8f, 1.4f, 0.02f, 0.035f) }
    val mid = remember { makeFlakes(22, 2, 1.5f, 2.6f, 0.04f, 0.07f) }
    val near = remember { makeFlakes(12, 3, 2.8f, 4.5f, 0.07f, 0.12f) }
    val pines = remember { makePines(18, 9) }
    Canvas(modifier = modifier) {
        val t = time.value
        drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1730), Color(0xFF16263F), Color(0xFF10090C))))
        drawFlakes(far, t, NySnow.copy(alpha = 0.30f))
        drawPines(pines, t)
        drawHills(NySnowShadow.copy(alpha = 0.8f), NySnow.copy(alpha = 0.95f))
        drawFlakes(mid, t, NySnow.copy(alpha = 0.55f))
        drawFlakes(near, t, NySnow.copy(alpha = 0.85f))
    }
}

// ---------------------------------------------------------------------------------------------
// Окно выбора оформления
// ---------------------------------------------------------------------------------------------

private val PickerPanel = Color(0xFF1A0E13)
private val PickerCard = Color(0xFF2B171E)
private val PickerText = Color(0xFFF7EDE8)
private val PickerMuted = Color(0xFFB9A5A5)

/**
 * Красивое окно выбора темы: три карточки с живым превью.
 * Работает и пультом (D-pad): фокус сразу стоит на текущей теме, выбор — по «OK».
 */
@Composable
internal fun ThemePickerDialog(
    current: NyTheme,
    onSelect: (NyTheme) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth(0.94f).widthIn(max = 900.dp)) {
            val narrow = maxWidth < 600.dp
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(PickerPanel)
                    .border(1.dp, NyGold.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                    .padding(if (narrow) 16.dp else 24.dp)
                    .then(if (narrow) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            ) {
                Text("Оформление", color = NyGold, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Выберите, как будет выглядеть ваш кинотеатр", color = PickerMuted, fontSize = 13.sp)
                Spacer(Modifier.height(16.dp))

                val themes = NyTheme.values().toList()
                if (narrow) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        themes.forEach { t -> ThemeCard(t, t == current, onClick = { onSelect(t) }, Modifier.fillMaxWidth()) }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        themes.forEach { t -> ThemeCard(t, t == current, onClick = { onSelect(t) }, Modifier.weight(1f)) }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    "Выбор запоминается. Закрыть окно — «Назад».",
                    color = PickerMuted,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ThemeCard(theme: NyTheme, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    if (selected) {
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .graphicsLayer {
                val sc = if (focused) 1.04f else 1f
                scaleX = sc
                scaleY = sc
            }
            .clip(shape)
            .background(PickerCard)
            .border(
                width = if (focused) 3.dp else if (selected) 2.dp else 1.dp,
                color = when {
                    focused -> NyGold
                    selected -> NyGold.copy(alpha = 0.75f)
                    else -> Color.White.copy(alpha = 0.08f)
                },
                shape = shape
            )
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        ThemePreview(
            theme,
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(10.dp))
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${theme.glyph}  ${theme.title}", color = PickerText, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (selected) {
                Text("✓ Выбрано", color = NyGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(theme.subtitle, color = PickerMuted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

/** Статичное превью темы (один кадр, без анимации — окно выбора должно открываться мгновенно). */
@Composable
private fun ThemePreview(theme: NyTheme, modifier: Modifier) {
    val stars = remember { makeStars(26, 31, 0.5f) }
    val flakes = remember { makeFlakes(26, 41, 0.8f, 2.2f, 0.03f, 0.05f) }
    val pines = remember { makePines(7, 9) }
    Canvas(modifier = modifier) {
        when (theme) {
            NyTheme.SNOWFALL -> {
                drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1730), Color(0xFF16263F), Color(0xFF10090C))))
                drawPines(pines, 0.6f)
                drawHills(NySnowShadow.copy(alpha = 0.8f), NySnow.copy(alpha = 0.95f))
                drawFlakes(flakes, 0.45f, NySnow.copy(alpha = 0.8f))
            }
            NyTheme.AURORA -> {
                drawRect(Brush.verticalGradient(listOf(Color(0xFF040F1F), Color(0xFF0A1D2E), Color(0xFF10090C))))
                drawStars(stars, 1.3f)
                drawAurora(2.2f)
                drawHills(NySnowShadow.copy(alpha = 0.55f), NySnow.copy(alpha = 0.9f))
            }
            NyTheme.CLASSIC -> {
                drawRect(Color(0xFF10090C))
                // схематичный «каталог»: шапка и три карточки
                drawRoundRect(NyGold, Offset(size.width * 0.06f, size.height * 0.08f), Size(size.width * 0.22f, size.height * 0.06f), CornerRadius(4.dp.toPx()))
                drawRoundRect(Color(0xFF741D32), Offset(size.width * 0.06f, size.height * 0.20f), Size(size.width * 0.16f, size.height * 0.08f), CornerRadius(5.dp.toPx()))
                drawRoundRect(Color(0xFF211116), Offset(size.width * 0.24f, size.height * 0.20f), Size(size.width * 0.16f, size.height * 0.08f), CornerRadius(5.dp.toPx()))
                val cw = size.width * 0.27f
                for (i in 0 until 3) {
                    val x = size.width * 0.06f + i * (cw + size.width * 0.045f)
                    drawRoundRect(Color(0xFF211116), Offset(x, size.height * 0.40f), Size(cw, size.height * 0.52f), CornerRadius(8.dp.toPx()))
                    drawRoundRect(Color(0xFF10090C), Offset(x + cw * 0.07f, size.height * 0.44f), Size(cw * 0.86f, size.height * 0.30f), CornerRadius(5.dp.toPx()))
                    drawRoundRect(Color(0xFFF7EDE8).copy(alpha = 0.8f), Offset(x + cw * 0.07f, size.height * 0.79f), Size(cw * 0.6f, size.height * 0.035f), CornerRadius(3.dp.toPx()))
                    drawRoundRect(Color(0xFFB9A5A5).copy(alpha = 0.6f), Offset(x + cw * 0.07f, size.height * 0.85f), Size(cw * 0.4f, size.height * 0.03f), CornerRadius(3.dp.toPx()))
                }
            }
        }
    }
}
