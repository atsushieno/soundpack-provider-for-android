package org.androidaudioplugin.soundpack.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

// This library runs with whichever Compose version the app resolves, which can be newer than the
// one it was compiled with. Experimental APIs change their signatures between versions, and then
// the app crashes with NoSuchMethodError. Use only stable ones in this module.

/** Material icons, as paths, so that apps need no icon dependency. */
internal object Icons {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

    val Add by lazy { icon("Add", "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z") }
    val Back by lazy { icon("Back", "M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z") }
    val Open by lazy { icon("Open", "M10 6L8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z") }
    val Expand by lazy { icon("Expand", "M16.59 8.59L12 13.17 7.41 8.59 6 10l6 6 6-6z") }
    val Folder by lazy { icon("Folder", "M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z") }
    val Sound by lazy { icon("Sound", "M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z") }
    val Warning by lazy { icon("Warning", "M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z") }
}

/** Title of a page, with a back button except on the first page. */
@Composable
internal fun PageHeader(title: String, back: (() -> Unit)?, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(onClick = back) { Icon(Icons.Back, "Back") }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        action()
    }
}

/** A row that opens something: what it is, where or what it contains, and its state. */
@Composable
internal fun ListRow(
    title: String,
    details: String?,
    icon: ImageVector?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    status: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = if (highlighted) colors.secondaryContainer else colors.surfaceContainer) {
        Row(Modifier.then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (icon != null) Icon(icon, null, tint = colors.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!details.isNullOrEmpty())
                    Text(details, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                status()
            }
            if (onClick != null) Icon(Icons.Open, null, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary)

/** Places its content in lines. Compose's FlowRow is experimental: see the note above. */
@Composable
internal fun WrapRow(modifier: Modifier = Modifier, spacing: Dp = 8.dp, content: @Composable () -> Unit) =
    Layout(content, modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        var x = 0
        var y = 0
        var line = 0
        var width = 0
        val positions = placeables.map { item ->
            if (x > 0 && x + item.width > constraints.maxWidth) {
                x = 0
                y += line
                line = 0
            }
            val position = x to y
            x += item.width + gap
            width = maxOf(width, x - gap)
            line = maxOf(line, item.height)
            position
        }
        layout(constraints.constrainWidth(width), constraints.constrainHeight(y + line)) {
            placeables.forEachIndexed { index, item -> item.placeRelative(positions[index].first, positions[index].second) }
        }
    }

/** A view hosted in another app's window has no back button to handle. */
@Composable
internal fun PageBack(enabled: Boolean, back: () -> Unit) {
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler(enabled, back)
}

internal fun appLabel(context: Context, packageName: String): String = try {
    val packages = context.packageManager
    packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
} catch (_: PackageManager.NameNotFoundException) { packageName }
