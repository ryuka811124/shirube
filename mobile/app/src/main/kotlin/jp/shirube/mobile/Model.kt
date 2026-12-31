package jp.shirube.mobile

import kotlinx.serialization.Serializable
import kotlin.math.cos
import kotlin.math.hypot

@Serializable
data class Point(val lon: Double, val lat: Double) {
    fun metresTo(o: Point): Double = hypot((lon - o.lon) * cos(Math.toRadians(lat)) * 111_320, (lat - o.lat) * 111_320)
}
@Serializable data class Situation(val mode: String, val hazard: String, val title: String, val exercise: Boolean = false)
@Serializable data class Shelter(
    val id: Int, val name: String, val capacity: Int, val occupancy: Int, val status: String, val at: Point, val district: String,
    val barrierFree: Boolean, val pets: Boolean, val generator: Boolean, val water: Boolean, val depthL1: Double = 0.0, val depthL2: Double = 0.0, val steep: Boolean = false,
) {
    val room get() = (capacity - occupancy).coerceAtLeast(0)
    /** The same rule as on the server: a shelter that would be under water is not offered. */
    fun usable(hazard: String) = when (hazard) { "flood_l1" -> depthL1 == 0.0 && !steep; "flood_l2" -> depthL2 == 0.0 && !steep; else -> true }
}
@Serializable data class Area(val name: String, val level: Int, val reason: String)
/** The part of the server's state that people in the field need. */
@Serializable data class FieldState(val situation: Situation, val shelters: List<Shelter>, val areas: List<Area>)

@Serializable data class Way(val line: List<Point>, val minutes: Double, val metres: Int, val goal: String, val wetMetres: Int, val via: List<String>)
@Serializable data class RouteAnswer(val ways: List<Way>, val message: String? = null)
@Serializable data class NewReport(val key: String, val kind: String, val severity: Int, val body: String, val lon: Double, val lat: Double, val observedAt: String, val source: String = "mobile")

val KINDS = listOf("flood" to "浸水", "road" to "道路", "building" to "建物", "landslide" to "土砂", "fire" to "火災", "injury" to "けが人", "lifeline" to "電気・水道")
fun levelName(level: Int) = when (level) { 3 -> "高齢者等避難"; 4 -> "避難指示"; else -> "緊急安全確保" }

/** Open shelters that can be used now, the nearest first; full ones go to the end. */
fun FieldState.sheltersFrom(here: Point): List<Shelter> =
    shelters.filter { it.status == "open" && it.usable(situation.hazard) }.sortedWith(compareBy({ it.room == 0 }, { it.at.metresTo(here) }))
