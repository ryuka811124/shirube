package jp.shirube.route

import java.util.PriorityQueue

class Path(val start: Int, val goal: Int, val roads: IntArray, val seconds: Double, val weight: Double, val lengthM: Double)

/** Weight of the way to the nearest of several goals, for every junction. */
class Reach(val weight: DoubleArray, val goal: IntArray)

class Router(private val graph: RoadGraph) {

    private class Open(val node: Int, val rank: Double) : Comparable<Open> {
        override fun compareTo(other: Open) = rank.compareTo(other.rank)
    }

    /**
     * Best way from [start] to any of [goals] (junction to handicap in seconds) by A*.
     * [factor] makes single roads less attractive; it is at least 1, so the estimate stays a lower bound.
     */
    fun find(start: Int, goals: Map<Int, Double>, now: Conditions, factor: DoubleArray? = null): Path? {
        if (goals.isEmpty()) return null
        val target = goals.entries.singleOrNull()?.let { graph.places[it.key] }
        // The straight line, 0.5 % shorter so that rounding never makes it longer than a straight road.
        fun left(n: Int) = if (target == null) 0.0 else graph.places[n].distanceTo(target) * 0.995 / now.topSpeed

        val best = DoubleArray(graph.size) { Double.POSITIVE_INFINITY }
        val via = IntArray(graph.size) { -1 }
        val before = IntArray(graph.size) { -1 }
        val done = BooleanArray(graph.size)
        val open = PriorityQueue<Open>()
        var goal = -1
        var goalRank = Double.POSITIVE_INFINITY
        best[start] = 0.0
        open += Open(start, left(start))
        while (open.isNotEmpty()) {
            val at = open.poll()
            if (at.rank >= goalRank) break
            val n = at.node
            if (done[n]) continue
            done[n] = true
            goals[n]?.let { handicap -> if (best[n] + handicap < goalRank) { goalRank = best[n] + handicap; goal = n } }
            graph.eachLink(n) { road, next ->
                val cost = if (done[next]) null else now.cost(graph.roads[road])
                if (cost != null) {
                    val total = best[n] + cost.weight * (factor?.get(road) ?: 1.0)
                    if (total < best[next]) {
                        best[next] = total; via[next] = road; before[next] = n
                        open += Open(next, total + left(next))
                    }
                }
            }
        }
        if (goal < 0) return null
        val roads = ArrayList<Int>()
        var n = goal
        while (n != start) { roads += via[n]; n = before[n] }
        return path(start, goal, roads.reversed().toIntArray(), now)
    }

    private fun path(start: Int, goal: Int, roads: IntArray, now: Conditions): Path {
        var seconds = 0.0; var weight = 0.0; var metres = 0.0
        for (r in roads) { val c = now.cost(graph.roads[r])!!; seconds += c.seconds; weight += c.weight; metres += graph.roads[r].lengthM }
        return Path(start, goal, roads, seconds, weight, metres)
    }

    /**
     * Up to [count] ways that really differ. After each one its roads are made less attractive and the search
     * runs again. A result is kept only if at most [MAX_SHARED] of it lies on a way already found and it costs
     * no more than [MAX_LONGER] times the best one.
     */
    fun alternatives(start: Int, goal: Int, now: Conditions, count: Int): List<Path> {
        val first = find(start, mapOf(goal to 0.0), now) ?: return emptyList()
        val found = mutableListOf(first)
        val factor = DoubleArray(graph.roads.size) { 1.0 }
        var last = first
        repeat(TRIES) {
            if (found.size >= count) return found
            for (r in last.roads) factor[r] *= PENALTY
            last = find(start, mapOf(goal to 0.0), now, factor) ?: return found
            if (last.weight <= first.weight * MAX_LONGER && found.all { shared(last, it) <= MAX_SHARED }) found += last
        }
        return found
    }

    /** Share of the length of [path] that lies on [other]. */
    fun shared(path: Path, other: Path): Double {
        if (path.lengthM == 0.0) return 1.0
        val known = other.roads.toHashSet()
        return path.roads.sumOf { if (it in known) graph.roads[it].lengthM else 0.0 } / path.lengthM
    }

    /** For every junction the weight of the way to the nearest goal; infinite where no way is left. */
    fun reach(goals: Collection<Int>, now: Conditions): Reach {
        val weight = DoubleArray(graph.size) { Double.POSITIVE_INFINITY }
        val nearest = IntArray(graph.size) { -1 }
        val open = PriorityQueue<Open>()
        for (g in goals) { weight[g] = 0.0; nearest[g] = g; open += Open(g, 0.0) }
        while (open.isNotEmpty()) {
            val at = open.poll()
            if (at.rank > weight[at.node]) continue
            graph.eachLink(at.node) { road, next ->
                val cost = now.cost(graph.roads[road])
                if (cost != null && at.rank + cost.weight < weight[next]) {
                    weight[next] = at.rank + cost.weight; nearest[next] = nearest[at.node]
                    open += Open(next, weight[next])
                }
            }
        }
        return Reach(weight, nearest)
    }

    companion object {
        const val PENALTY = 1.5
        const val MAX_SHARED = 0.6
        const val MAX_LONGER = 2.2
        const val TRIES = 12
    }
}
