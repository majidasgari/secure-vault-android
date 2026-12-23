package ir.maxv.securevault.core

/** One infobox row of a note: a plain value, or a link to another note ([target]). */
data class RelationField(
    val label: String,
    val value: String,
    /** The note this row points at ("" for plain text). */
    val target: String = "",
    /** The target note's emoji label, when the vault has one. */
    val emoji: String? = null,
) {
    val isLink: Boolean get() = target.isNotEmpty()
}

/**
 * A note's fields in both directions: its own rows ([out]) and the links other notes make to it
 * ([incoming]). Mirrors the desktop `Index.relations_of`.
 */
data class RelationsView(
    val out: List<RelationField>,
    val incoming: List<RelationField>,
) {
    val hasAny: Boolean get() = out.isNotEmpty() || incoming.isNotEmpty()
}

/** One entity of the knowledge graph: a note taking part in at least one live edge. */
data class GraphNode(
    val path: String,
    val name: String,
    val emoji: String?,
    /** The entity's kind — the last segment of its parent folder (``افراد``, ``شرکت ها``…). */
    val type: String,
    val degree: Int,
)

data class GraphEdge(val from: String, val to: String, val label: String)

/** A page of the graph as the view asked for it (the desktop `Index.graph` contract). */
data class GraphBatch(
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
    val totalNodes: Int,
    val totalEdges: Int,
    val hasMore: Boolean,
)

/** One node's position on the canvas, in canvas pixels at zoom 1. */
data class GraphPoint(val path: String, var x: Float, var y: Float)

/**
 * The knowledge graph's rules and layout as pure functions.
 *
 * The batching mirrors `Index.graph()` in the desktop vault: entity notes are ordinary notes and a
 * relation is a labelled edge; a page is `limit` nodes by degree (or the neighbours of `seeds`) and
 * the edges between what is already loaded. The layout is the same seeded force relaxation the web
 * UI uses, so the same vault comes out in the same shape on every device.
 */
object Graph {
    /** 20 nodes per level, a level opens when zoom passes its threshold (same as the desktop UI). */
    const val BATCH_SIZE = 20
    const val ZOOM_STEP = 1.5
    const val MAX_ZOOM = 6.0
    const val MIN_ZOOM = 0.3

    fun zoomThreshold(level: Int): Float =
        Math.pow(ZOOM_STEP, (level - 1).coerceAtLeast(0).toDouble()).toFloat()

    /** Select one page of the graph. */
    fun batch(
        nodes: List<GraphNode>,
        edges: List<GraphEdge>,
        limit: Int = BATCH_SIZE,
        seeds: Collection<String>? = null,
        exclude: Collection<String>? = null,
    ): GraphBatch {
        val excludeSet = exclude?.toSet().orEmpty()
        val adjacency = HashMap<String, MutableSet<String>>()
        for (edge in edges) {
            adjacency.getOrPut(edge.from) { HashSet() }.add(edge.to)
            adjacency.getOrPut(edge.to) { HashSet() }.add(edge.from)
        }
        val candidates = if (seeds != null) {
            val seedSet = seeds.toSet()
            nodes.filter { node ->
                node.path !in excludeSet &&
                    adjacency[node.path].orEmpty().any { it in seedSet }
            }
        } else {
            nodes.filter { it.path !in excludeSet }
        }
        val sorted = candidates.sortedWith(
            compareByDescending<GraphNode> { it.degree }.thenBy { it.path }
        )
        val selected = if (limit > 0) sorted.take(limit) else sorted
        val selectedSet = selected.mapTo(HashSet()) { it.path }
        val loaded = excludeSet + selectedSet
        val pageEdges = edges.filter {
            it.from in loaded && it.to in loaded && (it.from in selectedSet || it.to in selectedSet)
        }
        val allPaths = nodes.mapTo(HashSet()) { it.path }
        return GraphBatch(
            nodes = selected,
            edges = pageEdges,
            totalNodes = nodes.size,
            totalEdges = edges.size,
            hasMore = (loaded intersect allPaths).size < nodes.size,
        )
    }

    /**
     * Seed every node on an ellipse around the centre, then relax it: every pair pushes apart,
     * every edge pulls its ends together, and the middle keeps the cloud in place. [scale] is the
     * display density (canvas pixels per dp), so the same constants keep their proportions on any
     * screen.
     */
    fun layout(
        nodes: List<GraphNode>,
        edges: List<GraphEdge>,
        width: Float,
        height: Float,
        scale: Float,
    ): Map<String, GraphPoint> {
        val points = LinkedHashMap<String, GraphPoint>()
        nodes.forEachIndexed { index, node ->
            val angle = index.toDouble() / nodes.size * Math.PI * 2
            points[node.path] = GraphPoint(
                node.path,
                (width / 2 + Math.cos(angle) * width * 0.42).toFloat(),
                (height / 2 + Math.sin(angle) * height * 0.40).toFloat(),
            )
        }
        val all = points.values.toList()
        val links = edges.mapNotNull { edge ->
            val a = points[edge.from] ?: return@mapNotNull null
            val b = points[edge.to] ?: return@mapNotNull null
            if (a === b) null else a to b
        }
        val repulsion = 10000f * scale * scale
        val rest = 200f * scale
        val aspect = maxOf(1f, width / maxOf(1f, height))
        val centreX = 0.003f / aspect
        val centreY = 0.003f
        repeat(STEPS) {
            for (i in all.indices) {
                val a = all[i]
                for (j in i + 1 until all.size) {
                    val b = all[j]
                    val dx = b.x - a.x
                    val dy = b.y - a.y
                    val dist = distance(dx, dy)
                    val push = repulsion / (dist * dist)
                    a.x -= dx / dist * push
                    a.y -= dy / dist * push
                    b.x += dx / dist * push
                    b.y += dy / dist * push
                }
            }
            for ((a, b) in links) {
                val dx = b.x - a.x
                val dy = b.y - a.y
                val dist = distance(dx, dy)
                val pull = (dist - rest) * 0.02f
                a.x += dx / dist * pull
                a.y += dy / dist * pull
                b.x -= dx / dist * pull
                b.y -= dy / dist * pull
            }
            for (p in all) {
                p.x += (width / 2 - p.x) * centreX
                p.y += (height / 2 - p.y) * centreY
            }
        }
        val marginX = 50f * scale
        val marginY = 32f * scale
        for (p in all) {
            p.x = p.x.coerceIn(minOf(marginX, width / 2), maxOf(marginX, width - marginX))
            p.y = p.y.coerceIn(minOf(marginY, height / 2), maxOf(marginY, height - marginY))
        }
        return points
    }

    /**
     * Relax only newly loaded nodes against everything already on the canvas, so an expansion does
     * not rearrange the graph the user is looking at.
     */
    fun relaxNew(
        newPaths: Collection<String>,
        points: Map<String, GraphPoint>,
        edges: List<GraphEdge>,
        scale: Float,
    ) {
        val newSet = newPaths.toSet()
        val all = points.values.toList()
        val fresh = newSet.mapNotNull { points[it] }
        val links = edges.mapNotNull { edge ->
            val a = points[edge.from] ?: return@mapNotNull null
            val b = points[edge.to] ?: return@mapNotNull null
            if (a === b) null else a to b
        }
        val repulsion = 6000f * scale * scale
        val rest = 180f * scale
        repeat(RELAX_NEW_STEPS) {
            for (a in fresh) {
                for (b in all) {
                    if (a === b) continue
                    val dx = b.x - a.x
                    val dy = b.y - a.y
                    val dist = distance(dx, dy)
                    val push = repulsion / (dist * dist)
                    a.x -= dx / dist * push
                    a.y -= dy / dist * push
                }
            }
            for ((a, b) in links) {
                val dx = b.x - a.x
                val dy = b.y - a.y
                val dist = distance(dx, dy)
                val pull = (dist - rest) * 0.03f
                if (a.path in newSet) {
                    a.x += dx / dist * pull
                    a.y += dy / dist * pull
                }
                if (b.path in newSet) {
                    b.x -= dx / dist * pull
                    b.y -= dy / dist * pull
                }
            }
        }
    }

    private fun distance(dx: Float, dy: Float): Float =
        kotlin.math.sqrt(dx * dx + dy * dy).let { if (it < 0.01f) 0.01f else it }

    private const val STEPS = 220
    private const val RELAX_NEW_STEPS = 90
}
