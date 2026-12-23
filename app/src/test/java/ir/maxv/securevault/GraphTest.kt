package ir.maxv.securevault

import ir.maxv.securevault.core.Graph
import ir.maxv.securevault.core.GraphEdge
import ir.maxv.securevault.core.GraphNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The knowledge graph's page selection and layout rules (the desktop `Index.graph` contract). */
class GraphTest {

    private fun node(path: String, degree: Int) =
        GraphNode(path = path, name = path.substringAfterLast('/'), emoji = null, type = "افراد", degree = degree)

    private val edges = listOf(
        GraphEdge("A.md", "B.md", "همکار"),
        GraphEdge("A.md", "C.md", "عضو"),
        GraphEdge("B.md", "D.md", "عضو"),
    )

    private val nodes = listOf(
        node("A.md", 2),
        node("B.md", 2),
        node("C.md", 1),
        node("D.md", 1),
    )

    @Test
    fun `the first page is the best connected nodes and their own edges`() {
        val page = Graph.batch(nodes, edges, limit = 2)
        assertEquals(listOf("A.md", "B.md"), page.nodes.map { it.path })
        assertEquals(listOf("همکار"), page.edges.map { it.label })
        assertEquals(4, page.totalNodes)
        assertEquals(3, page.totalEdges)
        assertTrue(page.hasMore)
    }

    @Test
    fun `the next page grows from the nodes in view and excludes what is loaded`() {
        val page = Graph.batch(nodes, edges, limit = 2, seeds = listOf("A.md", "B.md"), exclude = listOf("A.md", "B.md"))
        assertEquals(listOf("C.md", "D.md"), page.nodes.map { it.path })
        assertEquals(setOf("عضو"), page.edges.map { it.label }.toSet())
        assertEquals(2, page.edges.size)
        assertFalse(page.hasMore)
    }

    @Test
    fun `a page with no unseen neighbour reports no more`() {
        val page = Graph.batch(nodes, edges, limit = 10, seeds = listOf("C.md"), exclude = nodes.map { it.path })
        assertTrue(page.nodes.isEmpty())
        assertFalse(page.hasMore)
    }

    @Test
    fun `layout is deterministic, bounded and spreads connected nodes apart`() {
        val first = Graph.layout(nodes, edges, width = 1080f, height = 1700f, scale = 2.75f)
        val second = Graph.layout(nodes, edges, width = 1080f, height = 1700f, scale = 2.75f)
        assertEquals(nodes.map { it.path }, first.keys.toList())
        for (path in first.keys) {
            val a = first[path]!!
            val b = second[path]!!
            assertEquals(a.x, b.x, 0.001f)
            assertEquals(a.y, b.y, 0.001f)
            assertTrue(a.x >= 0f && a.x <= 1080f)
            assertTrue(a.y >= 0f && a.y <= 1700f)
        }
        val a = first["A.md"]!!
        val c = first["C.md"]!!
        assertTrue(a.x != c.x || a.y != c.y)
    }
}
