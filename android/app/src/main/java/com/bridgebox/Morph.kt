package com.bridgebox

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.*

private val shapes = listOf(
    RoundedPolygon.star(9, innerRadius = .8f, rounding = CornerRounding(.2f)),
    RoundedPolygon.star(4, innerRadius = .6f, rounding = CornerRounding(.3f)),
    RoundedPolygon(6, rounding = CornerRounding(.3f)),
    RoundedPolygon.star(12, innerRadius = .85f, rounding = CornerRounding(.15f)),
    RoundedPolygon.circle(8),
)
private val morphs = shapes.indices.map { Morph(shapes[it], shapes[(it + 1) % shapes.size]) }

/** Expressive shape that turns and morphs from one shape to the next. */
@Composable
fun MorphBadge(icon: ImageVector, size: Int, move: Boolean) {
    val t = if (move && !Prefs.calm) rememberInfiniteTransition(label = "m").animateFloat(0f, morphs.size.toFloat(),
        infiniteRepeatable(tween(morphs.size * 1400, easing = LinearEasing)), label = "t").value else 0f
    val color = MaterialTheme.colorScheme.primary
    Box(Modifier.size(size.dp), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val i = t.toInt() % morphs.size
            val step = FastOutSlowInEasing.transform(t - t.toInt())
            val path = morphs[i].toPath(step).asComposePath()
            rotate(t * 72f) {
                translate(center.x, center.y) { scale(this.size.minDimension / 2, Offset.Zero) { drawPath(path, color) } }
            }
        }
        Icon(icon, null, Modifier.size((size / 2.4f).dp), MaterialTheme.colorScheme.onPrimary)
    }
}
