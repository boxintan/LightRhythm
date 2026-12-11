package com.example.lightrhythm

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.lightrhythm.ui.theme.RhythmPalette as Palette
import kotlin.math.cos
import kotlin.math.sin

internal fun Modifier.rhythmBackground() = background(
    Brush.linearGradient(
        0f to Palette.Canvas,
        0.42f to Color(0xFFF1EFFB),
        0.82f to Palette.Canvas,
    )
)

@Composable
internal fun RhythmHeader(onBack: (() -> Unit)? = null, action: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "返回首页")
            }
        } else {
            Image(painterResource(R.drawable.lightrhythm_brand), null, Modifier.size(44.dp))
        }
        Column(Modifier.weight(1f)) {
            Text("光律", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("LightRhythm", style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
        }
        action()
    }
}

@Composable
internal fun RhythmHome(
    loading: Boolean,
    error: String?,
    onChoose: () -> Unit,
    onCamera: (() -> Unit)?,
    onDemo: (() -> Unit)?,
    modifier: Modifier = Modifier,
    headerAction: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize().rhythmBackground(), contentAlignment = Alignment.TopCenter) {
        val pageHeight = maxHeight
        val heroHeight = (pageHeight * 0.31f).coerceIn(134.dp, 252.dp)
        Column(
            Modifier.widthIn(max = 472.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = pageHeight)
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            RhythmHeader(action = headerAction)
            Spacer(Modifier.height(24.dp))
            Box {
                Canvas(Modifier.matchParentSize()) {
                    drawGlint(Offset(size.width * 0.95f, size.height * 0.25f), 6.dp.toPx(), Color(0xFFABC1ED))
                    drawGlint(Offset(size.width * 0.88f, size.height * 0.54f), 4.dp.toPx(), Color(0xFF8CB8EA))
                    drawGlint(Offset(size.width * 0.98f, size.height * 0.79f), 5.dp.toPx(), Color(0xFFA69BDD))
                }
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "修正照片里的\n频闪横纹",
                        modifier = Modifier.semantics { heading() },
                        fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.7).sp, color = Palette.Ink,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("减轻 LED 频闪造成的明暗条带。", color = Palette.Muted, fontSize = 14.sp)
                }
            }
            RhythmOrb(Modifier.fillMaxWidth().height(heroHeight))
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HomeAction("选择照片", "从相册导入需要修正的照片", HomeGlyph.Photo, !loading, onChoose)
                onCamera?.let {
                    HomeAction("实时修复", "打开相机，预览横纹检测与修复", HomeGlyph.Camera, !loading, it)
                }
                onDemo?.let {
                    HomeAction("体验演示样片", "导入样片，看看修复前后的变化", HomeGlyph.Orb, !loading, it)
                }
            }
            if (loading || error != null) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        error ?: "正在读取照片…",
                        color = if (error != null) MaterialTheme.colorScheme.error else Palette.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            Spacer(Modifier.weight(1f))
            Text(
                "保留原图，另存副本",
                Modifier.align(Alignment.CenterHorizontally),
                color = Palette.Muted,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

private enum class HomeGlyph { Photo, Camera, Orb, Chevron }

@Composable
private fun HomeAction(title: String, subtitle: String, glyph: HomeGlyph, enabled: Boolean, onClick: () -> Unit) {
    val primary = glyph == HomeGlyph.Photo
    val camera = glyph == HomeGlyph.Camera
    val shape = RoundedCornerShape(22.dp)
    val surface = when {
        primary -> listOf(Color(0xFFEBF2FC), Color(0xFFDFE8F6))
        camera -> listOf(Color(0xFFEEF2FC), Color(0xFFE5EAF9))
        else -> listOf(Color(0xFFE4EBF7), Color(0xFFF0F4FB))
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (primary) 78.dp else 68.dp)
            .alpha(if (enabled) 1f else 0.65f)
            .shadow(
                if (primary) 9.dp else 2.dp, shape,
                ambientColor = Color(0xFF6880A8), spotColor = Color(0xFF6880A8),
            )
            .clip(shape)
            .background(Brush.linearGradient(surface))
            .border(1.dp, Brush.linearGradient(listOf(Color.White, Palette.Border)), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val tileShape = RoundedCornerShape(14.dp)
        Box(
            Modifier.size(if (primary) 48.dp else 42.dp)
                .background(Brush.linearGradient(listOf(Color(0xFFCBD9ED), Color(0xFFF4F8FF))), tileShape)
                .border(1.dp, Color.White.copy(alpha = 0.65f), tileShape),
            contentAlignment = Alignment.Center,
        ) {
            ActionIcon(glyph, Palette.Blue, Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Ink)
            Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.Muted)
        }
        val arrowShape = RoundedCornerShape(50)
        Box(
            Modifier.size(32.dp).background(
                when {
                    primary -> Palette.Blue
                    camera -> Color(0xFFD8E3F6)
                    else -> Color.Transparent
                }, arrowShape,
            ),
            contentAlignment = Alignment.Center,
        ) {
            ActionIcon(HomeGlyph.Chevron, if (primary) Color.White else Palette.Blue, Modifier.size(15.dp))
        }
    }
}

@Composable
private fun ActionIcon(glyph: HomeGlyph, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(1.65f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun outline(x: Float, y: Float, w: Float, h: Float, r: Float) =
            drawRoundRect(color, point(x, y), Size(w * unit, h * unit), CornerRadius(r * unit), style = stroke)
        when (glyph) {
            HomeGlyph.Photo -> {
                outline(3f, 4f, 18f, 16f, 3f)
                drawCircle(color, 1.5f * unit, point(8.5f, 9f))
                drawPath(Path().apply {
                    moveTo(4f * unit, 16f * unit)
                    lineTo(9f * unit, 12f * unit)
                    lineTo(12f * unit, 15f * unit)
                    lineTo(16f * unit, 11f * unit)
                    lineTo(20f * unit, 15f * unit)
                }, color, style = stroke)
            }
            HomeGlyph.Camera -> {
                outline(3f, 6f, 18f, 14f, 3f)
                drawLine(color, point(9f, 3.5f), point(15f, 3.5f), stroke.width, StrokeCap.Round)
                drawCircle(color, 3.5f * unit, point(12f, 13f), style = stroke)
            }
            HomeGlyph.Orb -> {
                drawCircle(Color(0xFFB4D5F6), 8f * unit, point(12f, 12f))
                drawCircle(color.copy(alpha = 0.55f), 8f * unit, point(12f, 12f), style = stroke)
                for (y in listOf(9f, 12f, 15f)) {
                    drawLine(color.copy(alpha = 0.6f), point(1f, y), point(23f, y), unit)
                }
            }
            HomeGlyph.Chevron -> drawPath(Path().apply {
                moveTo(9f * unit, 5f * unit)
                lineTo(16f * unit, 12f * unit)
                lineTo(9f * unit, 19f * unit)
            }, color, style = stroke)
        }
    }
}

@Composable
private fun RhythmOrb(modifier: Modifier) {
    Canvas(modifier) {
        val artScale = minOf(size.width / 345f, size.height / 235f)
        val left = (size.width - 345f * artScale) / 2
        val top = (size.height - 235f * artScale) / 2
        withTransform({
            translate(left, top)
            scale(artScale, artScale, Offset.Zero)
        }) {
            val center = Offset(172f, 117f)
            val radius = 89f
            drawCircle(
                Brush.radialGradient(listOf(Color(0x66839CC6), Color.Transparent), Offset(172f, 136f), 114f),
                114f,
                Offset(172f, 136f),
            )
            for (i in 0..4) {
                val entry = 83f + i * 17f
                val exit = 104f + i * 10f
                drawPath(
                    Path().apply {
                        moveTo(6f, entry)
                        cubicTo(56f, entry - 5f + i, 75f, exit, 110f, exit)
                        cubicTo(192f, exit + 3f, 272f, exit, 338f, exit)
                    },
                    Brush.horizontalGradient(
                        0f to Color.Transparent,
                        0.22f to Color(0xFF9DBCEB),
                        0.7f to Color(0xFFB8CBF3),
                        1f to Color.Transparent,
                        endX = 338f,
                    ),
                    style = Stroke(if (i == 1 || i == 2) 4.5f else 2.2f),
                )
            }
            for (i in 0..34) {
                val angle = i * 0.191f
                val distance = 95f + (i % 7) * 2.1f
                val point = center + Offset(cos(angle) * distance, sin(angle) * distance)
                drawCircle(if (i % 4 == 0) Color(0x918D9CDF) else Color(0x7088B8EE), if (i % 5 == 0) 1.65f else 0.8f, point)
            }
            drawCircle(
                Brush.linearGradient(
                    0f to Color(0xFFFAFBFF),
                    0.26f to Color(0xFFE1EAFB),
                    0.55f to Color(0xFF9FC5E9),
                    0.82f to Color(0xFF5796D2),
                    1f to Color(0xFF3F72B4),
                    start = Offset(161f, 23f), end = Offset(131f, 210f),
                ), radius, center,
            )
            val disc = Path().apply { addOval(Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius)) }
            clipPath(disc) {
                drawCircle(
                    Brush.radialGradient(listOf(Color(0xE3A3EEFC), Color.Transparent), Offset(222f, 164f), 126f),
                    126f,
                    Offset(222f, 164f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(Color(0xEBFFFFFF), Color.Transparent), Offset(143f, 69f), 75f),
                    75f,
                    Offset(143f, 69f),
                )
                for (i in 0..4) {
                    val entry = 82f + i * 18f
                    val end = 101f + i * 9f
                    drawPath(Path().apply {
                        moveTo(75f, entry)
                        cubicTo(124f, entry - 5f + i * 2f, 172f, end + (2 - i) * 6f, 263f, end)
                    }, Color.White.copy(alpha = if (i == 2) 0.76f else 0.53f), style = Stroke(if (i == 2) 3f else 1.7f))
                }
            }
            drawCircle(Color(0xFFD6E8FF), radius, center, style = Stroke(2.4f))
            drawCircle(Color.White.copy(alpha = 0.53f), radius - 4f, center, style = Stroke(1.15f))
            drawArc(Color.White.copy(alpha = 0.7f), 212f, 108f, false,
                Offset(101f, 46f), Size(142f, 142f), style = Stroke(1.4f, cap = StrokeCap.Round))
            drawArc(Color(0xBCE0F6FF), 20f, 128f, false,
                Offset(102f, 48f), Size(140f, 140f), style = Stroke(1.15f, cap = StrokeCap.Round))
            drawGlint(Offset(23f, 163f), 7f, Color(0xFF94C6ED))
            drawGlint(Offset(48f, 208f), 4.5f, Color(0xFF9BACE7))
            drawGlint(Offset(13f, 225f), 4f, Color(0xFFAB9DD8))
            drawGlint(Offset(325f, 88f), 7f, Color(0xFFA1B7F4))
            drawGlint(Offset(332f, 161f), 5f, Color(0xFF8DB6EE))
        }
    }
}

private fun DrawScope.drawGlint(center: Offset, radius: Float, tint: Color) {
    drawCircle(Brush.radialGradient(listOf(tint, Color.Transparent), center, radius), radius, center)
    drawCircle(Color.White.copy(alpha = 0.88f), radius * 0.23f, center)
}
