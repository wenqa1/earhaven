package com.earhaven.rebuild

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** A small, local record-sleeve mark. The grooves vary by ID; no media reads or cover decoding. */
@Composable
internal fun LibrarySleeve(
    icon: ImageVector, description: String? = null, seed: Int = 0,
    selected: Boolean = false, large: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val paper = if (selected) colors.primary else colors.secondaryContainer
    val ink = if (selected) colors.onPrimary else colors.onSecondaryContainer
    val edge = if (large) 72.dp else 48.dp
    Box(
        Modifier.size(edge).clip(RoundedCornerShape(if (large) 18.dp else 12.dp))
            .background(paper)
            .drawBehind {
                // Keep the centre quiet; only the outer corners carry the cut lines.
                val centre = Offset(size.width * (.44f + (seed and 3) * .04f), size.height * .52f)
                val groove = Stroke(width = 1.dp.toPx())
                for (i in 0..3) {
                    drawCircle(
                        color = ink.copy(alpha = if (i == 1) .20f else .10f),
                        radius = size.minDimension * (.36f + i * .068f), center = centre, style = groove,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, modifier = Modifier.size(if (large) 30.dp else 24.dp), tint = ink)
    }
}

@Composable
internal fun LibraryBlank(
    icon: ImageVector, title: String, hint: String, actionFirst: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LibrarySleeve(icon, large = !actionFirst)
        Text(
            title, Modifier.padding(top = 6.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        if (actionFirst) action?.invoke()
        Text(
            hint, Modifier.widthIn(max = 340.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        if (!actionFirst) action?.invoke()
    }
}
