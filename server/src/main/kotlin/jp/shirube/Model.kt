package jp.shirube

import jp.shirube.route.ClosureKind
import jp.shirube.route.Hazard
import jp.shirube.route.Obstacle
import jp.shirube.route.Point
import jp.shirube.route.Travel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Something the user can correct; the message is shown as it is. */
class Refused(val status: Int, message: String) : Exception(message)

fun refuse(message: String): Nothing = throw Refused(422, message)
fun missing(what: String): Nothing = throw Refused(404, "${what}が見つかりません")

// ---------------------------------------------------------------- what the screens show

@Serializable data class User(val login: String, val name: String, val org: String, val orgName: String, val role: String)
@Serializable data class Org(val id: String, val name: String, val short: String)
@Serializable data class Situation(val mode: String, val hazard: String, val title: String, val since: String, val exercise: Boolean)

@Serializable data class Shelter(
    val id: Int, val name: String, val capacity: Int, val occupancy: Int, val status: String,
    val barrierFree: Boolean, val pets: Boolean, val generator: Boolean, val water: Boolean, val note: String,
    val at: Point, val district: String, val depthL1: Double, val depthL2: Double, val shaking: String, val steep: Boolean, val updatedAt: String,
)
@Serializable data class Closure(
    val id: Int, val roadId: Int, val road: String, val kind: String, val cause: String, val note: String, val org: String,
    val since: String, val exercise: Boolean, val line: List<Point>, val people: Int,
)
@Serializable data class Incident(
    val id: Int, val kind: String, val hazard: String, val urgency: Int, val title: String, val detail: String, val people: Int?, val caller: String,
    val status: String, val openedAt: String, val closedAt: String?, val at: Point, val district: String, val road: String, val exercise: Boolean,
    val reports: Int, val notes: List<Note>,
)
@Serializable data class Note(val at: String, val by: String, val org: String?, val body: String)
@Serializable data class Report(
    val id: Int, val kind: String, val severity: Int, val body: String, val source: String, val by: String, val org: String,
    val observedAt: String, val receivedAt: String, val status: String, val incidentId: Int?, val duplicateOf: Int?,
    val at: Point, val district: String, val road: String, val exercise: Boolean, val similar: List<Int>,
)
@Serializable data class ResponseUnit(
    val id: Int, val callSign: String, val kind: String, val org: String, val status: String, val incidentId: Int?,
    val at: Point, val line: List<Point>, val eta: Int?,
)
@Serializable data class Area(
    val id: Int, val name: String, val level: Int, val reason: String, val org: String, val issuedAt: String, val exercise: Boolean,
    val residents: Int, val over65: Int, val buildings: Int, val shape: JsonElement,
)
@Serializable data class Ack(val org: String, val by: String, val at: String)
@Serializable data class Bulletin(
    val id: Int, val kind: String, val title: String, val body: String, val org: String, val by: String, val at: String,
    val to: List<String>, val acks: List<Ack>, val exercise: Boolean,
)
@Serializable data class Facility(val name: String, val kind: String, val at: Point)
@Serializable data class District(val name: String, val at: Point)
@Serializable data class CutOff(val residents: Int, val over65: Int, val districts: List<String>, val shape: JsonElement?)

/** Everything a screen needs at the start; later only the parts that changed are sent. */
@Serializable data class Snapshot(
    val now: String, val user: User, val orgs: List<Org>, val facilities: List<Facility>, val districts: List<District>,
    val situation: Situation, val shelters: List<Shelter>, val closures: List<Closure>, val incidents: List<Incident>,
    val reports: List<Report>, val units: List<ResponseUnit>, val areas: List<Area>, val bulletins: List<Bulletin>, val cutOff: List<CutOff>,
)
@Serializable data class Change(val topic: String, val data: JsonElement, val note: String? = null)

// ---------------------------------------------------------------- what the screens send

@Serializable data class Login(val login: String, val password: String)
@Serializable data class NewShelter(
    val name: String, val capacity: Int, val lon: Double, val lat: Double, val barrierFree: Boolean = false, val pets: Boolean = false,
    val generator: Boolean = false, val water: Boolean = false, val note: String = "",
)
@Serializable data class ShelterChange(val status: String? = null, val occupancy: Int? = null, val note: String? = null)
@Serializable data class NewClosure(val roadId: Int, val kind: ClosureKind = ClosureKind.CLOSED, val cause: String, val note: String = "")
@Serializable data class NewIncident(
    val kind: String, val urgency: Int, val title: String, val detail: String = "", val people: Int? = null, val caller: String = "", val lon: Double, val lat: Double,
)
@Serializable data class IncidentChange(val status: String? = null, val urgency: Int? = null, val note: String? = null)
@Serializable data class Dispatch(val unitId: Int)
@Serializable data class NewReport(
    val key: String? = null, val kind: String, val severity: Int, val body: String, val lon: Double, val lat: Double,
    val observedAt: String? = null, val source: String = "web",
)
@Serializable data class Triage(val action: String, val incidentId: Int? = null, val reportId: Int? = null, val closeRoad: Boolean = false)
@Serializable data class AreaShape(val ring: List<Point>? = null, val districts: List<String>? = null, val hazard: String? = null)
@Serializable data class NewArea(val name: String, val level: Int, val reason: String = "", val shape: AreaShape)
@Serializable data class NewBulletin(val kind: String, val title: String, val body: String = "", val to: List<String>)
@Serializable data class NewSituation(val mode: String, val hazard: String, val title: String)
@Serializable data class RouteRequest(
    val from: Point, val to: Point? = null, val shelterId: Int? = null, val travel: Travel = Travel.WALK,
    /** Roads closed only for this question. */
    val alsoClosed: List<Int> = emptyList(), val hazard: Hazard? = null,
)
@Serializable data class Simulation(val closed: List<Int>, val hazard: Hazard? = null)

// ---------------------------------------------------------------- answers

@Serializable data class RouteAnswer(
    val usual: Way?, val ways: List<Way>, val blocked: List<Blocked>, val hazard: Hazard, val travel: Travel, val millis: Double, val message: String?,
)
@Serializable data class Way(
    val line: List<Point>, val minutes: Double, val metres: Int, val shelterId: Int?, val goal: String,
    val shared: Int, val wetMetres: Int, val narrowMetres: Int, val steepMetres: Int, val via: List<String>,
)
/** A place where the usual way is interrupted now. */
@Serializable data class Blocked(val roadId: Int, val road: String, val why: Obstacle, val depth: Double, val at: Point, val simulated: Boolean)
@Serializable data class SimulationAnswer(
    val cutOff: List<CutOff>, val newlyCutOff: Int, val longer: Int, val longerDistricts: List<Longer>, val allocation: List<Move>, val withoutPlace: Int, val millis: Double,
)
@Serializable data class Longer(val district: String, val minutesBefore: Double, val minutesNow: Double?)
@Serializable data class Move(val district: String, val shelter: String, val shelterId: Int, val people: Int, val minutes: Double)
@Serializable data class Candidate(val unitId: Int, val callSign: String, val kind: String, val org: String, val minutes: Double, val metres: Int, val fits: Boolean, val line: List<Point>, /** What is left on foot or by boat when the roads end before the place. */ val rest: Int)
@Serializable data class Site(
    val district: String, val road: String, val roadId: Int, val roadMetres: Int, val roadLine: List<Point>, val depthL1: Double, val depthL2: Double,
    val shaking: String, val steep: Boolean, val residents500: Int, val warnings: List<String>,
)
@Serializable data class Impact(
    val residents: Int, val over65: Int, val buildings: Int, val km2: Double, val roadKm: Double, val shelters: List<String>, val closures: Int, val shape: JsonElement,
)
@Serializable data class Problem(val message: String)
