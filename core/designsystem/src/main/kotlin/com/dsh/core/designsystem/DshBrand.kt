package com.dsh.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 7-лепестковый векторный логотип DSH 2.0 (`viewBox 0 0 40 40`, stroke 1,85, повороты `-11°..+13°`).
 */
@Composable
fun DshLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 29.dp,
    tint: Color = Dsh.colors.accent,
    contentDescription: String? = null,
) {
    Icon(
        imageVector = DshGlyphs.Dsh,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    )
}

/**
 * Логотип `.logo`: 7-лепестковый знак DSH + слово «DSH» (21 sp, Bold, tracking -1.2 sp).
 */
@Composable
fun DshLogoWordmark(
    modifier: Modifier = Modifier,
    label: String = "DSH",
    markSize: Dp = 29.dp,
    tint: Color = Dsh.colors.accent,
    textColor: Color = Dsh.colors.ink,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        DshLogoMark(size = markSize, tint = tint)
        Text(
            text = label,
            style = TextStyle(
                fontFamily = DshFonts.display,
                fontWeight = FontWeight.SemiBold,
                fontSize = 21.sp,
                lineHeight = 25.sp,
                letterSpacing = (-1.1).sp,
            ),
            color = textColor,
            maxLines = 1,
        )
    }
}

/**
 * 3D-лента бренда DSH 2.0 (`dsh_brand_ribbon.webp` с чистым прозрачным альфа-каналом для обеих тем).
 */
@Composable
fun DshRibbonArt(
    modifier: Modifier = Modifier,
    size: Dp = 150.dp,
    contentDescription: String? = null,
) {
    Image(
        painter = painterResource(id = R.drawable.dsh_brand_ribbon),
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

/**
 * Фирменная кобальтовая hero-панель `.panel`:
 * градиент `125deg` (`#1946E8 → #2857FF`), радиус 21 dp, padding 20 dp,
 * параметрический орнамент из 35 вращающихся эллипсов `230×230` (opacity 0.52).
 */
@Composable
fun DshCobaltPanel(
    modifier: Modifier = Modifier,
    contentPadding: Dp = 20.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(DshSpace.panelRadius)
    val gradient = Brush.linearGradient(
        colors = listOf(Color(0xFF1946E8), Color(0xFF2857FF)),
        start = Offset.Zero,
        end = Offset.Infinite,
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(gradient),
    ) {
        // Параметрический орнамент из DSH2.html: 35 эллипсов (rx 53+0.85i, ry 91-0.95i, rot 3.7i)
        Canvas(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 70.dp, y = (-28).dp)
                .size(230.dp),
        ) {
            val scale = size.width / 230f
            val strokeColor = Color(0xFF9FB5FF).copy(alpha = 0.52f)
            val stroke = Stroke(width = (0.8f * scale).coerceAtLeast(1f))
            val center = Offset(size.width / 2f, size.height / 2f)
            for (i in 0 until 35) {
                val rx = (53f + 0.85f * i) * scale
                val ry = (91f - 0.95f * i) * scale
                rotate(degrees = 3.7f * i, pivot = center) {
                    drawOval(
                        color = strokeColor,
                        topLeft = Offset(center.x - rx, center.y - ry),
                        size = Size(rx * 2f, ry * 2f),
                        style = stroke,
                    )
                }
            }
        }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content,
            )
        }
    }
}

/**
 * Заголовок `.hero`: `45sp` Liberation Serif с опциональной курсивной второй строкой
 * («Ваш код. / *В любом месте.*», «Что создадим / *сегодня?*»).
 */
@Composable
fun DshHeroHeading(
    primaryLine: String,
    italicLine: String? = null,
    modifier: Modifier = Modifier,
    color: Color = Dsh.colors.ink,
    textAlign: TextAlign = TextAlign.Start,
    fontSize: TextUnit = 45.sp,
) {
    val lineHeight = fontSize * 1.04f
    val annotated = buildAnnotatedString {
        append(primaryLine)
        if (!italicLine.isNullOrBlank()) {
            append("\n")
            withStyle(SpanStyle(fontStyle = FontStyle.Italic, fontWeight = FontWeight.Normal)) {
                append(italicLine)
            }
        }
    }
    Text(
        text = annotated,
        style = Dsh.type.hero.copy(fontSize = fontSize, lineHeight = lineHeight),
        color = color,
        textAlign = textAlign,
        modifier = modifier,
    )
}
