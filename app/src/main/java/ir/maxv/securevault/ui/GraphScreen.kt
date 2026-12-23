package ir.maxv.securevault.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.maxv.securevault.core.Graph
import ir.maxv.securevault.core.GraphBatch
import ir.maxv.securevault.core.GraphEdge
import ir.maxv.securevault.core.GraphNode
import ir.maxv.securevault.core.GraphPoint
import ir.maxv.securevault.core.VaultPaths
import ir.maxv.securevault.core.tr
import kotlin.math.cos
import kotlin.math.sin

/** One node on the canvas, with the level that loaded it (older levels fade). */
private data class UiNode(val node: GraphNode, val x: Float, val y: Float, val level: Int)

/** The graph page's state: the loaded pages, the viewport and the selection. */
private class GraphUi(
    private val load: (Int, Collection<String>?, Collection<String>?) -> GraphBatch,
    private val scale: Float,
    private val width: Float,
    private val height: Float,
) {
    var nodes by mutableStateOf<List<UiNode>>(emptyList())
    var edges by mutableStateOf<List<GraphEdge>>(emptyList())
    var totalNodes by mutableIntStateOf(0)
    var totalEdges by mutableIntStateOf(0)
    var hasMore by mutableStateOf(false)
    var level by mutableIntStateOf(1)
    var loadingMore by mutableStateOf(false)
    var selected by mutableStateOf<String?>(null)
    var k by mutableFloatStateOf(1f)
    var tx by mutableFloatStateOf(0f)
    var ty by mutableFloatStateOf(0f)

    private val folderColours = HashMap<String, Color>()

    /** First page (top 20 by degree), laid out on the whole canvas. */
    fun reset() {
        val batch = load(Graph.BATCH_SIZE, null, null)
        totalNodes = batch.totalNodes
        totalEdges = batch.totalEdges
        hasMore = batch.hasMore
        level = 1
        loadingMore = false
        selected = null
        k = 1f
        tx = 0f
        ty = 0f
        val points = Graph.layout(batch.nodes, batch.edges, width, height, scale)
        nodes = batch.nodes.mapNotNull { node ->
            points[node.path]?.let { UiNode(node, it.x, it.y, 1) }
        }
        edges = batch.edges
    }

    /** Pinch/pan: zoom around the pinch centre, and open the next level past its threshold. */
    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val newK = (k * zoom).coerceIn(Graph.MIN_ZOOM.toFloat(), Graph.MAX_ZOOM.toFloat())
        val worldX = (centroid.x - tx) / k
        val worldY = (centroid.y - ty) / k
        tx = centroid.x - worldX * newK + pan.x
        ty = centroid.y - worldY * newK + pan.y
        k = newK
        if (hasMore && !loadingMore && k >= Graph.zoomThreshold(level + 1)) {
            val seeds = nodesInView()
            if (seeds.isEmpty()) return
            level += 1
            loadingMore = true
            merge(load(Graph.BATCH_SIZE, seeds, nodes.map { it.node.path }))
            loadingMore = false
        }
    }

    private fun merge(batch: GraphBatch) {
        totalNodes = batch.totalNodes
        totalEdges = batch.totalEdges
        hasMore = batch.hasMore
        if (batch.nodes.isEmpty()) {
            level = (level - 1).coerceAtLeast(1)
            return
        }
        val existing = nodes.associateBy { it.node.path }
        val fresh = batch.nodes.filter { it.path !in existing }
        if (fresh.isEmpty()) {
            level = (level - 1).coerceAtLeast(1)
            return
        }
        val points = LinkedHashMap<String, GraphPoint>()
        for (item in nodes) points[item.node.path] = GraphPoint(item.node.path, item.x, item.y)
        val freshSet = fresh.mapTo(HashSet()) { it.path }
        val fallbackX = (width / 2 - tx) / k
        val fallbackY = (height / 2 - ty) / k
        val spread = 120f * scale / maxOf(0.5f, k)
        fresh.forEachIndexed { index, node ->
            var sumX = 0f
            var sumY = 0f
            var count = 0
            for (edge in batch.edges) {
                val other = when {
                    edge.from == node.path -> edge.to
                    edge.to == node.path -> edge.from
                    else -> null
                } ?: continue
                if (other in freshSet) continue
                val anchor = existing[other] ?: continue
                sumX += anchor.x
                sumY += anchor.y
                count++
            }
            val angle = index.toDouble() / fresh.size * Math.PI * 2
            val cx = if (count > 0) sumX / count else fallbackX
            val cy = if (count > 0) sumY / count else fallbackY
            points[node.path] = GraphPoint(
                node.path,
                (cx + cos(angle) * spread).toFloat(),
                (cy + sin(angle) * spread).toFloat(),
            )
        }
        val freshEdges = batch.edges.filter { it.from in points && it.to in points }
        Graph.relaxNew(fresh.map { it.path }, points, freshEdges, scale)
        val merged = nodes.toMutableList()
        for (node in fresh) {
            points[node.path]?.let { point -> merged.add(UiNode(node, point.x, point.y, level)) }
        }
        nodes = merged
        val known = edges.mapTo(HashSet()) { "${it.from}|${it.to}|${it.label}" }
        edges = edges + freshEdges.filter { "${it.from}|${it.to}|${it.label}" !in known }
    }

    private fun nodesInView(): List<String> {
        val margin = 24f * scale
        return nodes.filter { item ->
            val sx = item.x * k + tx
            val sy = item.y * k + ty
            sx >= -margin && sx <= width + margin && sy >= -margin && sy <= height + margin
        }.map { it.node.path }
    }

    fun radiusOf(degree: Int): Float = (7f + minOf(7, degree)) * scale

    fun nodeAt(x: Float, y: Float): UiNode? {
        var best: UiNode? = null
        var bestDistance = Float.MAX_VALUE
        for (item in nodes) {
            val sx = item.x * k + tx
            val sy = item.y * k + ty
            val hit = radiusOf(item.node.degree) * k + 14f * scale
            val dx = x - sx
            val dy = y - sy
            val distance = dx * dx + dy * dy
            if (distance <= hit * hit && distance < bestDistance) {
                best = item
                bestDistance = distance
            }
        }
        return best
    }

    /** Select the node under the finger, or clear the selection on empty space. */
    fun selectAt(x: Float, y: Float) {
        selected = nodeAt(x, y)?.node?.path
    }

    /** Bring a neighbour (picked from the panel) into the middle of the screen. */
    fun centreOn(path: String) {
        val item = nodes.firstOrNull { it.node.path == path } ?: return
        tx = width / 2 - item.x * k
        ty = height / 2 - item.y * k
    }

    fun neighboursOf(path: String): Set<String> {
        val out = HashSet<String>()
        for (edge in edges) {
            if (edge.from == path) out.add(edge.to)
            if (edge.to == path) out.add(edge.from)
        }
        return out
    }

    fun colourOf(path: String): Color {
        val folder = VaultPaths.parentOf(path)
        return folderColours.getOrPut(folder) {
            val index = folderColours.size
            if (index < PALETTE.size) Color(PALETTE[index]) else Color.hsv((index * 137.508f) % 360f, 0.68f, 0.48f)
        }
    }

    companion object {
        private val PALETTE = longArrayOf(
            0xFF3b82f6, 0xFF10b981, 0xFFf59e0b, 0xFFec4899,
            0xFF8b5cf6, 0xFF06b6d4, 0xFFef4444, 0xFF14b8a6,
            0xFFf97316, 0xFF6366f1, 0xFF84cc16, 0xFFd946ef,
        )
    }
}

/**
 * The knowledge graph: the desktop view's reading of the same vault — nodes sized by degree and
 * coloured per folder, labelled edges, zoom opens the next 20 entities and fades the older levels,
 * a tap selects a node and lists where you can go next.
 */
@Composable
fun GraphScreen(
    loadBatch: (Int, Collection<String>?, Collection<String>?) -> GraphBatch,
    onOpenNote: (String) -> Unit,
    reloadKey: Any? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current.density
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val ui = remember(width, height, reloadKey) {
            GraphUi(loadBatch, density, width, height).apply { reset() }
        }
        val measurer = rememberTextMeasurer()
        val nodeStyle = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium)
        val edgeStyle = TextStyle(fontSize = 9.sp)
        val surfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
        val primary = MaterialTheme.colorScheme.primary
        val onSurface = MaterialTheme.colorScheme.onSurface

        if (ui.totalNodes == 0) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    tr("هنوز رابطه‌ای در والت نیست."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = surfaceVariant,
                )
            }
            return@BoxWithConstraints
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(ui) {
                    detectTapGestures(
                        onTap = { offset -> ui.selectAt(offset.x, offset.y) },
                        onDoubleTap = { offset ->
                            ui.nodeAt(offset.x, offset.y)?.let { onOpenNote(it.node.path) }
                        },
                    )
                }
                .pointerInput(ui) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        ui.transform(centroid, pan, zoom)
                    }
                }
        ) {
            val drawn = ui.nodes
            val byPath = drawn.associateBy { it.node.path }
            val selected = ui.selected
            val near = if (selected != null) ui.neighboursOf(selected) else emptySet()
            withTransform({
                translate(ui.tx, ui.ty)
                scale(ui.k, ui.k, pivot = Offset.Zero)
            }) {
                for (edge in ui.edges) {
                    val a = byPath[edge.from] ?: continue
                    val b = byPath[edge.to] ?: continue
                    val isNear = selected != null && (edge.from == selected || edge.to == selected)
                    val dim = selected != null && !isNear
                    val bothPast = a.level < ui.level && b.level < ui.level
                    val alpha = when {
                        dim -> 0.10f
                        bothPast -> 0.16f
                        isNear -> 0.9f
                        else -> 0.5f
                    }
                    drawLine(
                        color = if (isNear) primary else surfaceVariant,
                        start = Offset(a.x, a.y),
                        end = Offset(b.x, b.y),
                        strokeWidth = (if (isNear) 1.8f else 1f) * density,
                        cap = StrokeCap.Round,
                        alpha = alpha,
                    )
                    if (isNear || (ui.k >= 1f && !dim && !bothPast)) {
                        val layout = measurer.measure(edge.label, style = edgeStyle)
                        drawText(
                            layout,
                            color = if (isNear) primary else surfaceVariant,
                            topLeft = Offset(
                                (a.x + b.x) / 2f - layout.size.width / 2f,
                                (a.y + b.y) / 2f - layout.size.height.toFloat(),
                            ),
                            alpha = if (isNear) 1f else 0.75f,
                        )
                    }
                }
                for (item in drawn) {
                    val node = item.node
                    val colour = ui.colourOf(node.path)
                    val isSelected = node.path == selected
                    val isNear = node.path in near
                    val dim = selected != null && !isSelected && !isNear
                    val past = item.level < ui.level
                    val alpha = when {
                        dim -> 0.25f
                        isSelected || isNear -> 1f
                        past -> 0.35f
                        else -> 1f
                    }
                    val radius = ui.radiusOf(node.degree)
                    if (isSelected) {
                        drawCircle(
                            color = primary,
                            radius = radius + 5f * density,
                            center = Offset(item.x, item.y),
                            style = Stroke(width = 2f * density),
                        )
                    }
                    drawCircle(
                        color = colour,
                        radius = radius,
                        center = Offset(item.x, item.y),
                        alpha = alpha,
                    )
                    val caption = (node.emoji?.let { "$it " } ?: "") + node.name
                    val layout = measurer.measure(caption, style = nodeStyle)
                    drawText(
                        layout,
                        color = onSurface,
                        topLeft = Offset(
                            item.x - layout.size.width / 2f,
                            item.y + radius + 4f * density,
                        ),
                        alpha = alpha,
                    )
                }
            }
        }

        // Count and the way back to the first view, over the canvas.
        Row(
            Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                if (ui.totalNodes > ui.nodes.size) {
                    tr("%s از %s گره · %s یال").format(ui.nodes.size, ui.totalNodes, ui.edges.size)
                } else {
                    tr("%s گره · %s یال").format(ui.nodes.size, ui.edges.size)
                },
                style = MaterialTheme.typography.labelSmall,
                color = surfaceVariant,
            )
            TextButton(onClick = { ui.reset() }) { Text(tr("بازنشانی نما")) }
        }

        val selectedPath = ui.selected
        if (selectedPath != null) {
            val item = ui.nodes.firstOrNull { it.node.path == selectedPath }
            if (item != null) {
                val rows = ui.edges.filter { it.from == selectedPath || it.to == selectedPath }
                Card(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(10.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            (item.node.emoji?.let { "$it " } ?: "") + item.node.name,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (item.node.type.isNotEmpty()) {
                            Text(
                                item.node.type,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = ui.colourOf(selectedPath),
                            )
                        }
                        if (rows.isNotEmpty()) {
                            LazyColumn(Modifier.heightIn(max = 160.dp)) {
                                items(rows.map { "${it.from}|${it.to}|${it.label}" }) { key ->
                                    val edge = rows.first { "${it.from}|${it.to}|${it.label}" == key }
                                    val outgoing = edge.from == selectedPath
                                    val other = if (outgoing) edge.to else edge.from
                                    val otherNode = ui.nodes.firstOrNull { it.node.path == other }
                                    val text = if (outgoing) {
                                        edge.label + " → " + (otherNode?.node?.name ?: VaultPaths.titleOf(other))
                                    } else {
                                        (otherNode?.node?.name ?: VaultPaths.titleOf(other)) + " → " + edge.label
                                    }
                                    Text(
                                        text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 6.dp)
                                            .pointerInput(other) {
                                                detectTapGestures {
                                                    ui.selected = other
                                                    ui.centreOn(other)
                                                }
                                            },
                                    )
                                }
                            }
                        }
                        TextButton(onClick = { onOpenNote(selectedPath) }) {
                            Text(tr("باز کردن یادداشت"))
                        }
                    }
                }
            }
        }
    }
}
