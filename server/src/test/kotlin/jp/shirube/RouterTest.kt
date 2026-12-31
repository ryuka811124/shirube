package jp.shirube

import jp.shirube.route.*
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

class RouterTest {
    private fun road(id: Int, a: Int, b: Int, metres: Double, places: List<Point>, r: Random? = null) = Road(
        id, a, b, "道$id", main = r?.nextInt(4) == 0, local = r?.nextInt(2) == 0, widthM = if (r?.nextInt(3) == 0) 4.0 else 12.0,
        lengthM = metres, bridge = r?.nextInt(12) == 0, underpass = false,
        depthL1 = if (r?.nextInt(8) == 0) listOf(0.3, 0.5, 1.0).random(r) else 0.0, depthL2 = if (r?.nextInt(4) == 0) listOf(0.3, 0.5, 2.0).random(r) else 0.0,
        shaking = listOf(5.0, 5.5, 6.0).random(r ?: Random(1)), steep = r?.nextInt(15) == 0, line = listOf(places[a], places[b]),
    )

    /** A town with random streets; every road is at least as long as the straight line. */
    private fun town(r: Random, side: Int = 9): RoadGraph {
        val places = List(side * side) { Point(142 + (it % side) * 0.0012 + r.nextDouble() * 0.0004, 33.5 + (it / side) * 0.0010 + r.nextDouble() * 0.0003) }
        val roads = ArrayList<Road>()
        for (n in places.indices) for (m in listOfNotNull(if (n % side < side - 1) n + 1 else null, if (n + side < places.size) n + side else null))
            if (r.nextInt(6) > 0) roads += road(roads.size + 1, n, m, places[n].distanceTo(places[m]) * (1 + r.nextDouble() * 0.4), places, r)
        return RoadGraph(IntArray(places.size) { it }, places, roads, DoubleArray(places.size) { 10.0 }, DoubleArray(places.size) { 3.0 })
    }

    private fun conditions(r: Random, graph: RoadGraph) = Conditions(
        Travel.entries.random(r), Hazard.entries.random(r),
        graph.roads.filter { r.nextInt(9) == 0 }.associate { it.id to ClosureKind.entries.random(r) },
    )

    /** Slow but obviously right: relax every road until nothing changes. */
    private fun plain(graph: RoadGraph, start: Int, now: Conditions): DoubleArray {
        val best = DoubleArray(graph.size) { Double.POSITIVE_INFINITY }
        best[start] = 0.0
        do {
            var changed = false
            for ((r, road) in graph.roads.withIndex()) {
                val w = now.cost(road)?.weight ?: continue
                val (a, b) = graph.from[r] to graph.to[r]
                if (best[a] + w < best[b]) { best[b] = best[a] + w; changed = true }
                if (best[b] + w < best[a]) { best[a] = best[b] + w; changed = true }
            }
        } while (changed)
        return best
    }

    private fun checkPath(graph: RoadGraph, p: Path, now: Conditions) {
        var at = p.start
        for (r in p.roads) {
            assertNull(now.obstacle(graph.roads[r]), "a blocked road must never be used")
            at = when (at) { graph.from[r] -> graph.to[r]; graph.to[r] -> graph.from[r]; else -> fail("the way has a gap") }
        }
        assertEquals(p.goal, at)
    }

    @Test fun `the way found is the best one, in 600 random towns`() {
        var none = 0
        repeat(600) { seed ->
            val r = Random(seed)
            val graph = town(r)
            val now = conditions(r, graph)
            val (start, goal) = r.nextInt(graph.size) to r.nextInt(graph.size)
            val expected = plain(graph, start, now)[goal]
            val found = Router(graph).find(start, mapOf(goal to 0.0), now)
            if (expected.isInfinite()) { assertNull(found); none++ } else {
                assertNotNull(found)
                checkPath(graph, found, now)
                assertTrue(abs(expected - found.weight) < 1e-6, "town $seed: $expected and ${found.weight}")
            }
        }
        assertTrue(none in 20..400, "the towns should have both cases, unreachable: $none")
    }

    @Test fun `with several goals the cheapest including its handicap wins`() = repeat(200) { seed ->
        val r = Random(seed + 5000)
        val graph = town(r)
        val now = conditions(r, graph)
        val start = r.nextInt(graph.size)
        val goals = (1..5).associate { r.nextInt(graph.size) to r.nextDouble() * 300 }
        val all = plain(graph, start, now)
        val expected = goals.minOf { all[it.key] + it.value }
        val found = Router(graph).find(start, goals, now)
        if (expected.isInfinite()) assertNull(found) else assertTrue(abs(expected - found!!.weight - goals.getValue(found.goal)) < 1e-6)
    }

    @Test fun `alternatives are open, different and not too long`() {
        var more = 0
        repeat(300) { seed ->
            val r = Random(seed + 9000)
            val graph = town(r, 12)
            val now = conditions(r, graph)
            val router = Router(graph)
            val ways = router.alternatives(r.nextInt(graph.size), r.nextInt(graph.size), now, 3)
            assertTrue(ways.size <= 3)
            if (ways.size > 1) more++
            for ((k, way) in ways.withIndex()) {
                checkPath(graph, way, now)
                assertTrue(way.weight >= ways[0].weight - 1e-9)
                assertTrue(way.weight <= ways[0].weight * Router.MAX_LONGER)
                for (other in ways.take(k)) assertTrue(router.shared(way, other) <= Router.MAX_SHARED)
            }
        }
        assertTrue(more > 100, "only $more towns had a second way")
    }

    @Test fun `reach agrees with single searches and finds who is cut off`() = repeat(100) { seed ->
        val r = Random(seed + 700)
        val graph = town(r)
        val now = conditions(r, graph)
        val goals = List(3) { r.nextInt(graph.size) }.distinct()
        val reach = Router(graph).reach(goals, now)
        val each = goals.map { plain(graph, it, now) }
        for (n in 0 until graph.size) {
            val expected = each.minOf { it[n] }
            if (expected.isInfinite()) { assertTrue(reach.weight[n].isInfinite()); assertEquals(-1, reach.goal[n]) }
            else { assertTrue(abs(expected - reach.weight[n]) < 1e-6); assertTrue(reach.goal[n] in goals) }
        }
    }

    @Test fun `closing a road makes the way longer, and closing the only one cuts it`() {
        val places = List(4) { Point(142 + it * 0.001, 33.5) }
        val roads = listOf(road(1, 0, 1, 100.0, places), road(2, 1, 2, 100.0, places), road(3, 0, 2, 400.0, places), road(4, 2, 3, 100.0, places))
        val graph = RoadGraph(IntArray(4) { it }, places, roads, DoubleArray(4), DoubleArray(4))
        val router = Router(graph)
        fun way(vararg closed: Pair<Int, ClosureKind>, travel: Travel = Travel.WALK) = router.find(0, mapOf(3 to 0.0), Conditions(travel, Hazard.NONE, closed.toMap()))
        assertEquals(300.0, way()!!.lengthM)
        assertEquals(500.0, way(2 to ClosureKind.CLOSED)!!.lengthM)
        assertNull(way(4 to ClosureKind.CLOSED))
        assertEquals(300.0, way(2 to ClosureKind.WALK_ONLY)!!.lengthM)
        assertEquals(500.0, way(2 to ClosureKind.WALK_ONLY, travel = Travel.CAR)!!.lengthM)
    }

    @Test fun `water stops cars before it stops people`() {
        val places = List(2) { Point(142 + it * 0.001, 33.5) }
        fun wet(depth: Double) = Road(1, 0, 1, "", false, false, 8.0, 100.0, false, false, depth, 2.0, 5.0, false, places)
        fun usable(depth: Double, travel: Travel, hazard: Hazard = Hazard.FLOOD_L1) = Conditions(travel, hazard, emptyMap()).cost(wet(depth)) != null
        assertTrue(usable(0.3, Travel.CAR)); assertFalse(usable(0.5, Travel.CAR))
        assertTrue(usable(0.5, Travel.WALK)); assertFalse(usable(1.0, Travel.WALK))
        assertFalse(usable(0.0, Travel.WALK, Hazard.FLOOD_L2)); assertTrue(usable(3.0, Travel.WALK, Hazard.NONE))
    }

    @Test fun `people are spread over the shelters at the lowest total time`() = repeat(300) { seed ->
        val r = Random(seed)
        val groups = IntArray(3) { r.nextInt(0, 4) }
        val room = IntArray(3) { r.nextInt(0, 4) }
        val cost = Array(3) { DoubleArray(3) { if (r.nextInt(5) == 0) Double.POSITIVE_INFINITY else r.nextInt(1, 20).toDouble() } }
        val result = allocate(groups, room, cost)
        for (i in 0..2) assertEquals(groups[i], result.people[i].sum() + result.left[i])
        for (j in 0..2) assertTrue((0..2).sumOf { result.people[it][j] } <= room[j])
        val placed = result.people.sumOf { it.sum() }
        val total = (0..2).sumOf { i -> (0..2).sumOf { j -> if (result.people[i][j] > 0) result.people[i][j] * cost[i][j] else 0.0 } }
        // Compare with trying everything, group by group.
        var best = -1 to Double.POSITIVE_INFINITY
        fun tryAll(i: Int, left: IntArray, done: Int, spent: Double) {
            if (i == 3) { if (done > best.first || done == best.first && spent < best.second) best = done to spent; return }
            for (x in 0..groups[i]) for (y in 0..groups[i] - x) for (z in 0..groups[i] - x - y) {
                val n = intArrayOf(x, y, z)
                if ((0..2).any { n[it] > left[it] || n[it] > 0 && cost[i][it].isInfinite() }) continue
                tryAll(i + 1, IntArray(3) { left[it] - n[it] }, done + n.sum(), spent + (0..2).sumOf { if (n[it] > 0) n[it] * cost[i][it] else 0.0 })
            }
        }
        tryAll(0, room.copyOf(), 0, 0.0)
        assertEquals(best.first, placed, "case $seed")
        assertTrue(abs(best.second - total) < 1e-6, "case $seed: ${best.second} and $total")
    }
}
