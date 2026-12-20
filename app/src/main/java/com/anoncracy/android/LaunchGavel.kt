package com.anoncracy.android

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

@Composable
internal fun LaunchGavel() {
    val motion = ValueAnimator.areAnimatorsEnabled()
    val time = if (motion) {
        rememberInfiniteTransition(label = "Launch").animateFloat(
            0f, 2.2f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "Gavel"
        )
    } else remember { mutableFloatStateOf(0f) }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .clearAndSetSemantics { contentDescription = "Loading Anoncracy" }
            .safeDrawingPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.sizeIn(maxWidth = 220.dp, maxHeight = 170.dp).aspectRatio(220f / 170f)) {
            val scale = min(size.width / 220, size.height / 170)
            scale(scale, scale, pivot = Offset.Zero) { drawGavel(time.value) }
        }
        Spacer(Modifier.height(8.dp))
        Text("Anoncracy", fontWeight = FontWeight.SemiBold, fontSize = 23.sp, maxLines = 1)
    }
}

// The refresh gesture owns one strike, independent of network completion.
@Composable
internal fun RefreshGavel(modifier: Modifier, finished: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val motion = ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(motion) {
        if (motion) progress.animateTo(1f, tween(700, easing = LinearEasing))
        else kotlinx.coroutines.delay(350)
        finished()
    }
    Canvas(modifier.size(96.dp, 76.dp).graphicsLayer {
        alpha = ((1f - progress.value) * 7f).coerceIn(0f, 1f)
    }) {
        val scale = min(size.width / 220, size.height / 170)
        scale(scale, scale, pivot = Offset.Zero) {
            drawGavel(if (motion) progress.value * 1.1f else 0f)
        }
    }
}

private val deep = Color(0xFF47298C)
private val violet = Color(0xFF7A4FE0)
private val lilac = Color(0xFFC2ABFF)
private val pearl = Color(0xFFF5EBFF)
private val enamel = listOf(lilac, violet, deep)
private val metal = listOf(violet, pearl, lilac, violet, deep)

private fun DrawScope.drawGavel(time: Float) {
    val lift = (time / .36f).coerceIn(0f, 1f)
    val fall = ((time - .36f) / .23f).coerceIn(0f, 1f)
    val impact = ((time - .59f) / .42f).coerceIn(0f, 1f)
    val settle = ((time - .59f) / .66f).coerceIn(0f, 1f)
    val angle = if (time < .59f) (12 + 9 * (1 - (1 - lift).pow(3))) * (1 - fall * fall)
                else 12 * (1 - exp(-6 * settle) * cos(10 * settle))
    fun capsule(x: Int, y: Int, w: Int, h: Int, r: Int, colors: List<Color>, across: Boolean = false) {
        val start = Offset(x.toFloat(), y.toFloat())
        val brush = Brush.linearGradient(colors, start, start + if (across) Offset(w.toFloat(),0f) else Offset(0f,h.toFloat()))
        drawRoundRect(brush, start, Size(w.toFloat(),h.toFloat()), CornerRadius(r.toFloat()))
    }
    fun star(x: Float, y: Float, r: Float) {
        val path = Path().apply {
            moveTo(x, y-r)
            quadraticTo(x,y,x+r,y)
            quadraticTo(x,y,x,y+r)
            quadraticTo(x,y,x-r,y)
            quadraticTo(x,y,x,y-r)
        }
        drawPath(path, lilac)
    }
    drawCircle(Brush.radialGradient(listOf(violet.copy(alpha = .22f), violet.copy(alpha = 0f)), Offset(106f,87f),84f), 84f, Offset(106f,87f))
    capsule(21,146,128,6,3,listOf(deep.copy(alpha=.28f),deep.copy(alpha=.02f)))
    capsule(28,134,114,13,6,enamel)
    capsule(37,125,96,12,5,listOf(lilac,violet,deep))
    capsule(40,126,89,2,1,listOf(pearl,lilac))
    if (impact > 0 && impact < 1) {
        val flash = lilac.copy(alpha = 1-impact)
        val radius = 29+42*impact
        drawOval(flash, Offset(82-radius,125-radius/6),Size(2*radius,radius/3),style=Stroke(1.6f))
        for (sign in listOf(-1,1)) for (k in 0..2) {
            val a = k*.46f+.12f
            val d = 33+impact*22
            val direction = Offset(sign*cos(a),-sin(a))
            val start = Offset(82f,125f)+direction*d
            drawLine(flash,start,start+direction*12f,2.5f,StrokeCap.Round)
        }
    }
    star(138f,36f,6+2*cos(time*5.712f))
    star(157f,50f,3f)
    star(21f,85f,4-1.5f*cos(time*5.712f))
    rotate(angle, Offset(188f,86f)) {
        capsule(91,79,107,14,7,enamel)
        capsule(129,76,74,20,10,enamel)
        capsule(138,79,55,2,1,listOf(pearl,lilac))
        capsule(124,75,8,22,3,metal)
        capsule(194,76,7,20,3,metal)
        capsule(60,55,44,62,8,listOf(deep,violet,lilac,violet,deep),true)
        capsule(58,68,48,36,5,listOf(violet,lilac,violet,deep),true)
        for (y in listOf(47,108)) {
            capsule(53,y,58,17,5,metal,true)
            capsule(57,y+2,49,2,1,listOf(pearl,lilac))
            capsule(56,y+13,52,3,1,listOf(violet,deep))
        }
        capsule(63,71,3,29,2,listOf(pearl,lilac))
        for (x in listOf(75,81,87)) capsule(x,80,2,12,1,listOf(pearl,lilac))
        capsule(72,76,20,2,1,listOf(pearl,lilac))
        capsule(72,94,20,2,1,listOf(pearl,lilac))
    }
}
