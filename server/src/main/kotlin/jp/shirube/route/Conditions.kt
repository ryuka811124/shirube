package jp.shirube.route

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable enum class Travel { @SerialName("walk") WALK, @SerialName("walk_slow") WALK_SLOW, @SerialName("car") CAR }
@Serializable enum class Hazard { @SerialName("none") NONE, @SerialName("flood_l1") FLOOD_L1, @SerialName("flood_l2") FLOOD_L2, @SerialName("quake") QUAKE }
@Serializable enum class ClosureKind { @SerialName("closed") CLOSED, @SerialName("walk_only") WALK_ONLY }
@Serializable enum class Obstacle { @SerialName("closed") CLOSED, @SerialName("water") WATER }

/** What using a road costs. [weight] is the time made longer by the danger: routes minimise it. */
data class Cost(val seconds: Double, val weight: Double)

/**
 * The state of the roads for one question: how somebody travels, which hazard is assumed, what is closed.
 * The limits are planning assumptions, kept in one place so that they can be discussed and changed.
 */
class Conditions(val travel: Travel, val hazard: Hazard, val closed: Map<Int, ClosureKind>) {

    fun depth(road: Road): Double = when (hazard) {
        Hazard.FLOOD_L1 -> road.depthL1
        Hazard.FLOOD_L2 -> road.depthL2
        else -> 0.0
    }

    /** Why the road cannot be used now, or null when it can. */
    fun obstacle(road: Road): Obstacle? {
        when (closed[road.id]) {
            ClosureKind.CLOSED -> return Obstacle.CLOSED
            ClosureKind.WALK_ONLY -> if (travel == Travel.CAR) return Obstacle.CLOSED
            null -> {}
        }
        return if (depth(road) > if (travel == Travel.CAR) CAR_DEPTH else WALK_DEPTH) Obstacle.WATER else null
    }

    fun cost(road: Road): Cost? {
        if (obstacle(road) != null) return null
        val depth = depth(road)
        var speed = when (travel) {
            Travel.WALK -> 1.2
            Travel.WALK_SLOW -> 0.75
            Travel.CAR -> if (road.main) 11.0 else if (road.local) 5.0 else 8.3
        }
        var danger = 1.0
        if (depth > 0) {
            speed *= if (depth <= 0.31) 0.6 else 0.4
            danger *= if (depth <= 0.31) 2.0 else 4.0
        }
        if (hazard == Hazard.QUAKE) {
            // Houses fall onto narrow roads first; slopes and bridges need care.
            if (road.shaking >= 6.0) danger *= if (road.widthM < 6) 3.0 else if (road.widthM < 12) 1.5 else 1.0
            else if (road.shaking >= 5.5 && road.widthM < 6) danger *= 1.6
            if (road.bridge && road.shaking >= 6.0) danger *= 1.5
        }
        if (road.steep && hazard != Hazard.NONE) danger *= 5.0
        val seconds = road.lengthM / speed
        return Cost(seconds, seconds * danger)
    }

    /** Fastest possible speed in m/s; A* needs a bound that is never too slow. */
    val topSpeed: Double get() = when (travel) { Travel.WALK -> 1.2; Travel.WALK_SLOW -> 0.75; Travel.CAR -> 11.0 }

    companion object {
        const val WALK_DEPTH = 0.51
        const val CAR_DEPTH = 0.31
    }
}
