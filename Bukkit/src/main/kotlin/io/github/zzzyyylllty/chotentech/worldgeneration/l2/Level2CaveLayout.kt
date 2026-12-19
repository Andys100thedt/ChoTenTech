package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import java.lang.Math.floorDiv
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Plans entire cave domains in world coordinates. Tiles index caves, never their route graph. */
internal class Level2CaveLayout(private val layout: Level2Layout) {
    /** rise is in half blocks above the industrial walking surface. roof is relative to deck Y. */
    data class Cell(val rise: Int, val roof: Int, val chamber: Boolean, val mouthDistance: Int)
    private data class Point(val x: Int, val z: Int)
    private class Domain(val center: Point, val rx: Int, val rz: Int, createCells: () -> Map<Point, Cell>) {
        val cells: Map<Point, Cell> by lazy(createCells)
        fun contains(p: Point): Boolean = inside(p, center, rx, rz)
    }
    private val domains = HashMap<Pair<Int, Int>, Domain?>()

    fun contains(x: Int, z: Int): Boolean = domain(x, z)?.contains(Point(x, z)) == true
    fun cell(x: Int, z: Int): Cell? {
        val p = Point(x, z)
        val domain = domain(x, z) ?: return null
        return if (domain.contains(p)) domain.cells[p] else null
    }

    private fun domain(x: Int, z: Int): Domain? {
        val key = floorDiv(x, TILE) to floorDiv(z, TILE)
        if (key !in domains) domains[key] = create(key.first, key.second)
        return domains[key]
    }

    private fun create(tx: Int, tz: Int): Domain? {
        val random = Random(layout.pick(tx, tz, 301, Int.MAX_VALUE))
        val center = Point(tx * TILE + 64 + random.nextInt(-6, 7), tz * TILE + 64 + random.nextInt(-6, 7))
        val rx = random.nextInt(31, 40)
        val rz = random.nextInt(31, 40)
        if (abs(center.x) - rx <= 12 || abs(center.z) - rz <= 12 ||
            layout.regionAt(center.x, center.z) != Level2Region.CLAY) return null
        fun inDomain(p: Point) = inside(p, center, rx, rz)
        // The domain is shared vertically. Each deck routes its own connected caves inside it.
        return Domain(center, rx, rz) {
            val portals = buildSet {
                for (x in center.x - rx..center.x + rx) for (z in center.z - rz..center.z + rz) {
                    val p = Point(x, z)
                    if (inDomain(p) && layout.corridor(x, z) && neighbours(p).any {
                        !inDomain(it) && layout.corridor(it.x, it.z)
                    }) add(p)
                }
            }
            val routeSalt = layout.deckSalt(301)
            val routeRandom = if (routeSalt == 301) random else Random(layout.pick(tx, tz, routeSalt, Int.MAX_VALUE))
            if (portals.isEmpty()) emptyMap() else createCells(center, rx, rz, portals, routeRandom)
        }
    }

    private fun createCells(center: Point, rx: Int, rz: Int, portals: Set<Point>, random: Random): Map<Point, Cell> {
        fun inDomain(p: Point) = inside(p, center, rx, rz)
        val carved = mutableSetOf<Point>()
        val chambers = mutableSetOf<Point>()
        fun carve(p: Point, radius: Int, chamber: Boolean = false) {
            for (dx in -radius..radius) for (dz in -radius..radius) {
                if (dx * dx + dz * dz > radius * radius) continue
                val q = Point(p.x + dx, p.z + dz)
                if (inDomain(q)) {
                    carved.add(q)
                    if (chamber) chambers.add(q)
                }
            }
        }
        fun curve(a: Point, b: Point) {
            val dx = b.x - a.x
            val dz = b.z - a.z
            val length = hypot(dx.toDouble(), dz.toDouble())
            if (length == 0.0) return
            val bend = random.nextDouble(-9.0, 9.0)
            val steps = (length * 3).roundToInt().coerceAtLeast(1)
            for (i in 0..steps) {
                val t = i.toDouble() / steps
                val sway = bend * sin(Math.PI * t)
                val p = Point(a.x + (dx * t - dz / length * sway).roundToInt(),
                    a.z + (dz * t + dx / length * sway).roundToInt())
                carve(p, if (layout.noise(p.x, p.z, 7, 302) < 0.35) 1 else 2)
            }
        }
        val nodes = mutableListOf(center)
        repeat(70) {
            val p = Point(center.x + random.nextInt(-rx + 7, rx - 6), center.z + random.nextInt(-rz + 7, rz - 6))
            if (nodes.size < 8 && inside(p, center, rx - 6, rz - 6) && nodes.all { distance(p, it) > 81 }) nodes.add(p)
        }
        for (p in nodes) carve(p, random.nextInt(3, 6), chamber = true)
        val joined = mutableListOf(nodes.first())
        val remaining = nodes.drop(1).toMutableList()
        val tree = mutableSetOf<Set<Point>>()
        while (remaining.isNotEmpty()) {
            val (a, b) = joined.flatMap { a -> remaining.map { b -> a to b } }.minBy { distance(it.first, it.second) }
            curve(a, b)
            tree.add(setOf(a, b))
            joined.add(b)
            remaining.remove(b)
        }
        nodes.flatMapIndexed { i, a -> nodes.drop(i + 1).map { b -> a to b } }
            .filter { (a, b) -> setOf(a, b) !in tree && distance(a, b) < 900 }
            .shuffled(random).take(2).forEach { (a, b) -> curve(a, b) }
        // Collapse each contiguous mouth into a single link, but retain its entire original width.
        val pending = portals.toMutableSet()
        while (pending.isNotEmpty()) {
            val strip = flood(pending.first()) { it in pending }
            pending.removeAll(strip)
            val mouth = strip.elementAt(strip.size / 2)
            curve(mouth, nodes.minBy { distance(it, mouth) })
            carved.addAll(strip)
        }
        // Repair only disconnected clipped tips. Search stays bounded by the domain mask.
        var connected = flood(center) { it in carved }
        for (target in carved.toList()) {
            if (target in connected) continue
            val queue = ArrayDeque(listOf(target))
            val previous = mutableMapOf<Point, Point?>(target to null)
            var end: Point? = null
            while (queue.isNotEmpty()) {
                val p = queue.removeFirst()
                if (p in connected) { end = p; break }
                for (q in neighbours(p)) if (inDomain(q) && q !in previous) {
                    previous[q] = p
                    queue.addLast(q)
                }
            }
            var p = checkNotNull(end) { "Cave footprint is disconnected" }
            while (true) {
                carve(p, 1)
                p = previous[p] ?: break
            }
            connected = flood(center) { it in carved }
        }
        // Every open boundary cell meets the industrial deck at exactly the same height.
        val rim = connected.filterTo(HashSet()) { p -> neighbours(p).any { !inDomain(it) } }
        val heights = connected.associateWithTo(HashMap()) { p ->
            if (p in rim) 0 else ((layout.noise(p.x, p.z, 15, 303) - 0.15) * 9).roundToInt().coerceIn(0, 6)
        }
        val queue = java.util.PriorityQueue(compareBy<Pair<Point, Int>> { it.second })
        heights.forEach { (p, h) -> queue.add(p to h) }
        while (queue.isNotEmpty()) {
            val (p, h) = queue.remove()
            if (heights[p] != h) continue
            for (q in neighbours(p)) {
                if ((heights[q] ?: continue) <= h + 1) continue
                heights[q] = h + 1
                queue.add(q to h + 1)
            }
        }
        val mouthDistances = portals.associateWithTo(mutableMapOf()) { 0 }
        val approaches = ArrayDeque(portals)
        while (approaches.isNotEmpty()) {
            val p = approaches.removeFirst()
            val dist = mouthDistances.getValue(p) + 1
            if (dist >= MOUTH_BLEND_LENGTH) continue
            for (q in neighbours(p)) {
                if (q in connected && mouthDistances.putIfAbsent(q, dist) == null) approaches.addLast(q)
            }
        }
        return heights.mapValues { (p, h) ->
            val chamber = p in chambers
            val walls = neighbours(p).count { it !in connected }
            val arch = 6 + (layout.noise(p.x, p.z, 9, 304) * 3).roundToInt() + (if (chamber) 1 else 0)
            val roof = maxOf(arch - walls.coerceAtMost(2), (h + 1) / 2 + 4)
            Cell(h, roof.coerceAtMost(10), chamber, mouthDistances[p] ?: MOUTH_BLEND_LENGTH)
        }
    }

    private fun flood(start: Point, allowed: (Point) -> Boolean): Set<Point> {
        val seen = mutableSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) for (q in neighbours(queue.removeFirst())) {
            if (allowed(q) && seen.add(q)) queue.addLast(q)
        }
        return seen
    }
    private fun neighbours(p: Point) = listOf(Point(p.x - 1, p.z), Point(p.x + 1, p.z), Point(p.x, p.z - 1), Point(p.x, p.z + 1))
    private fun distance(a: Point, b: Point): Int = (a.x - b.x) * (a.x - b.x) + (a.z - b.z) * (a.z - b.z)

    companion object {
        const val MOUTH_BLEND_LENGTH = 6
        private const val TILE = 128
        private fun inside(p: Point, center: Point, rx: Int, rz: Int): Boolean {
            val dx = (p.x - center.x).toDouble() / rx
            val dz = (p.z - center.z).toDouble() / rz
            return dx * dx + dz * dz <= 1.0
        }
    }
}
