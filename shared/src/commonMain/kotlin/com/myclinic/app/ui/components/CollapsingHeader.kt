package com.myclinic.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt

/**
 * A screen whose [header] slides up out of view as the [content] list is
 * scrolled down, and comes back when scrolling up. [pinnedTop] and
 * [pinnedBottom] (e.g. a warning bar and tabs) always stay visible, above
 * and below the header. [content] should be a scrolling list (LazyColumn).
 */
@Composable
fun CollapsingHeader(
    modifier: Modifier = Modifier,
    pinnedTop: @Composable () -> Unit = {},
    header: @Composable () -> Unit,
    pinnedBottom: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    var headerHeight by remember { mutableIntStateOf(0) }
    // 0 = header fully shown; -headerHeight = fully hidden.
    var offset by remember { mutableFloatStateOf(0f) }
    val connection = remember {
        object : NestedScrollConnection {
            private fun move(dy: Float): Offset {
                val next = (offset + dy).coerceIn(-headerHeight.toFloat(), 0f)
                val used = next - offset
                offset = next
                return Offset(0f, used)
            }

            // Scrolling down the list: hide the header first, then scroll the list.
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0) move(available.y) else Offset.Zero

            // Scrolling up: the list returns to its top first, then the header comes back.
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y > 0) move(available.y) else Offset.Zero
        }
    }
    Column(modifier.nestedScroll(connection)) {
        pinnedTop()
        Box(
            Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                headerHeight = placeable.height
                if (offset < -headerHeight) offset = -headerHeight.toFloat()
                val visible = (placeable.height + offset.roundToInt()).coerceAtLeast(0)
                layout(placeable.width, visible) { placeable.place(0, offset.roundToInt()) }
            },
        ) { header() }
        pinnedBottom()
        Box(Modifier.weight(1f)) { content() }
    }
}
