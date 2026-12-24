package app.small.airlive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp

/**
 * 6.0.1 round 1: what Compose itself laid out in a render, read after the frame's layout: every semantics node (what it
 * says, whether it takes a tap, its box in px of the window) and the view's system-gesture exclusion rects. The bug
 * button's node carries its pointer input on the same box, so its bounds are the box that takes touches.
 */
internal class SemSeen {
    /** [label]: for a node that takes a tap, the words drawn inside it (a button's text sits on a child node). */
    data class Node(val desc: String?, val text: String?, val tap: Boolean, val r: Rect, val label: String? = null)

    var nodes: List<Node> = emptyList()
    private var rects: List<android.graphics.Rect> = emptyList()

    /** The bug button's touch box (the node read as "Report a problem" that takes a tap). */
    fun bug(): Rect? = nodes.firstOrNull { it.desc == "Report a problem" && it.tap }?.r

    /** Everything else that takes a tap or shows text and overlaps [r] (the page's own content under the button). */
    fun under(r: Rect): List<Node> = nodes.filter { n ->
        n.desc != "Report a problem" && (n.tap || n.text != null) && n.r.width > 0f && n.r.height > 0f && n.r.overlaps(r)
    }

    /**
     * The rects the view kept out of the system's back swipe while the frame was drawn (Android 10+; what Compose's
     * systemGestureExclusion set; read at draw time, since the node takes its rect back when the render is disposed).
     */
    fun exclusion(): List<android.graphics.Rect> = rects

    /** Put inside the composition (draws nothing, 1 dp, top-left): it reads the tree once the frame is laid out. */
    @Composable
    fun Probe() {
        val v = LocalView.current
        Box(Modifier.size(1.dp).drawBehind { rects = v.systemGestureExclusionRects.map { android.graphics.Rect(it) } }.onGloballyPositioned {
            val root = (v as? RootForTest)?.semanticsOwner?.unmergedRootSemanticsNode ?: return@onGloballyPositioned
            val out = ArrayList<Node>()
            fun words(n: SemanticsNode): List<String> =
                (n.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: emptyList()) + n.children.flatMap { words(it) }
            fun walk(n: SemanticsNode) {
                val c = n.config
                val tap = c.contains(SemanticsActions.OnClick)
                out += Node(
                    c.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull(),
                    c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
                    tap, n.boundsInRoot, if (tap) words(n).joinToString(" ").ifEmpty { null } else null,
                )
                n.children.forEach { walk(it) }
            }
            walk(root)
            nodes = out
        })
    }
}
