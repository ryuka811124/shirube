package jp.shirube.route

/** Who goes where: [people] of each group per shelter, and how many of each group found no place. */
class Allocation(val people: Array<IntArray>, val left: IntArray)

/**
 * Distributes groups over shelters so that as many people as possible get a place and the sum of
 * (people x travel time) is as small as possible: a minimum-cost flow, solved by successive shortest paths.
 * [cost] is infinite where no way exists.
 */
fun allocate(groups: IntArray, room: IntArray, cost: Array<DoubleArray>): Allocation {
    val g = groups.size
    val s = room.size
    val flow = Array(g) { IntArray(s) }
    val waiting = groups.copyOf()
    val free = IntArray(s) { maxOf(room[it], 0) }
    // Labels: groups 0 until g, shelters g until g + s.
    while (true) {
        val dist = DoubleArray(g + s) { Double.POSITIVE_INFINITY }
        val before = IntArray(g + s) { -1 }
        for (i in 0 until g) if (waiting[i] > 0) dist[i] = 0.0
        // Going back along used places has a negative cost, hence Bellman-Ford. The graph is tiny.
        do {
            var changed = false
            for (i in 0 until g) for (j in 0 until s) {
                if (cost[i][j].isInfinite()) continue
                if (dist[i] + cost[i][j] < dist[g + j] - EPS) { dist[g + j] = dist[i] + cost[i][j]; before[g + j] = i; changed = true }
                if (flow[i][j] > 0 && dist[g + j] - cost[i][j] < dist[i] - EPS) { dist[i] = dist[g + j] - cost[i][j]; before[i] = g + j; changed = true }
            }
        } while (changed)
        val end = (0 until s).filter { free[it] > 0 && dist[g + it].isFinite() }.minByOrNull { dist[g + it] } ?: break
        // The most that fits through this chain of moves.
        var amount = free[end]
        var node = g + end
        while (before[node] >= 0) {
            if (node < g) amount = minOf(amount, flow[node][before[node] - g])
            node = before[node]
        }
        amount = minOf(amount, waiting[node])
        waiting[node] -= amount
        free[end] -= amount
        node = g + end
        while (before[node] >= 0) {
            if (node >= g) flow[before[node]][node - g] += amount else flow[node][before[node] - g] -= amount
            node = before[node]
        }
    }
    return Allocation(flow, waiting)
}

private const val EPS = 1e-9
