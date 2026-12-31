package jp.shirube

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.*
import io.ktor.serialization.JsonConvertException
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.*
import io.ktor.server.http.content.staticFiles
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.*
import jp.shirube.route.Point
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.postgresql.util.PSQLException
import java.io.File
import kotlin.time.Duration.Companion.seconds

private const val COOKIE = "shirube"
private val LAYERS = setOf("ground", "contour", "road", "rail", "building", "district", "flood_l1", "flood_l2", "quake", "hillshade")

private val ApplicationCall.token: String?
    get() = request.cookies[COOKIE] ?: request.headers["Authorization"]?.removePrefix("Bearer ")?.takeIf { it.isNotBlank() }

private fun ApplicationCall.id() = parameters["id"]?.toIntOrNull() ?: missing("データ")
private fun ApplicationCall.place(): Point {
    val lon = parameters["lon"]?.toDoubleOrNull() ?: refuse("位置が正しくありません")
    val lat = parameters["lat"]?.toDoubleOrNull() ?: refuse("位置が正しくありません")
    return Point(lon, lat)
}

fun Application.shirube(service: Service, geoserver: String, files: File?, hosts: Set<String> = setOf("localhost", "127.0.0.1")) {
    install(ContentNegotiation) { json(Json) }
    install(WebSockets) { pingPeriod = 20.seconds; maxFrameSize = 4096 }
    install(StatusPages) {
        suspend fun ApplicationCall.say(status: Int, message: String) = respond(HttpStatusCode.fromValue(status), Problem(message))
        exception<Refused> { call, e -> call.say(e.status, e.message!!) }
        exception<BadRequestException> { call, _ -> call.say(400, "送信された内容を読み取れません") }
        exception<JsonConvertException> { call, _ -> call.say(400, "送信された内容を読み取れません") }
        exception<PSQLException> { call, e ->
            // 23...: a rule of the database was broken, for example an unknown kind.
            if (e.sqlState?.startsWith("23") == true) call.say(422, "入力内容に使えない値があります")
            else { call.application.environment.log.error("database", e); call.say(500, "処理できませんでした") }
        }
        exception<Throwable> { call, e -> call.application.environment.log.error("unexpected", e); call.say(500, "処理できませんでした") }
    }
    // A page of another site must not reach this server through a name that points to this computer.
    intercept(ApplicationCallPipeline.Plugins) {
        if (call.request.host() !in hosts) { call.respondText("unknown host", status = HttpStatusCode(421, "Misdirected Request")); finish(); return@intercept }
        val origin = call.request.headers["Origin"]
        if (origin != null && runCatching { Url(origin).host }.getOrNull() !in hosts) { call.respondText("unknown origin", status = HttpStatusCode.Forbidden); finish(); return@intercept }
        call.response.headers.append("X-Content-Type-Options", "nosniff")
        call.response.headers.append("Referrer-Policy", "same-origin")
        call.response.headers.append("Content-Security-Policy", "default-src 'self'; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; worker-src 'self' blob:; connect-src 'self'; frame-ancestors 'none'")
    }
    val maps = HttpClient(CIO) { install(HttpTimeout) { requestTimeoutMillis = 15_000 } }
    monitor.subscribe(ApplicationStopped) { maps.close() }
    monitor.subscribe(ApplicationStarted) { launch { service.driveUnits() } }

    routing {
        get("/healthz") { call.respondText("ok") }
        route("/api") {
            post("/login") {
                val (token, user) = service.login(call.receive())
                call.response.cookies.append(Cookie(COOKIE, token, path = "/", httpOnly = true, maxAge = 12 * 3600, extensions = mapOf("SameSite" to "Strict")))
                // The phone app keeps the token itself and asks for it.
                if (call.request.queryParameters["token"] == "1") call.respond(mapOf("token" to token, "name" to user.name, "org" to user.orgName)) else call.respond(user)
            }
            post("/logout") { call.token?.let { service.logout(it) }; call.response.cookies.append(Cookie(COOKIE, "", path = "/", maxAge = 0)); call.respond(HttpStatusCode.NoContent) }

            suspend fun RoutingContext.user() = service.user(call.token)
            get("/state") { call.respond(service.snapshot(user())) }
            get("/chronology") { user(); call.respond(service.chronology()) }
            get("/site") { user(); call.respond(service.siteAt(call.place())) }
            get("/export/{name}.geojson") { user(); call.respondText(service.export(call.parameters["name"]!!).toString(), ContentType("application", "geo+json")) }

            post("/shelters") { call.respond(HttpStatusCode.Created, mapOf("id" to service.addShelter(user(), call.receive()))) }
            patch("/shelters/{id}") { service.changeShelter(user(), call.id(), call.receive()); call.respond(HttpStatusCode.NoContent) }
            post("/closures") { call.respond(HttpStatusCode.Created, mapOf("id" to service.close(user(), call.receive()))) }
            delete("/closures/{id}") { service.lift(user(), call.id()); call.respond(HttpStatusCode.NoContent) }
            post("/incidents") { call.respond(HttpStatusCode.Created, mapOf("id" to service.addIncident(user(), call.receive()))) }
            patch("/incidents/{id}") { service.changeIncident(user(), call.id(), call.receive()); call.respond(HttpStatusCode.NoContent) }
            get("/incidents/{id}/candidates") { user(); call.respond(service.candidates(call.id())) }
            post("/incidents/{id}/dispatch") { service.dispatch(user(), call.id(), call.receive<Dispatch>().unitId); call.respond(HttpStatusCode.NoContent) }
            post("/reports") { call.respond(HttpStatusCode.Created, mapOf("id" to service.addReport(user(), call.receive()))) }
            post("/reports/{id}/triage") { service.triage(user(), call.id(), call.receive()); call.respond(HttpStatusCode.NoContent) }
            post("/areas/impact") { user(); call.respond(service.impactOf(call.receive())) }
            post("/areas") { call.respond(HttpStatusCode.Created, mapOf("id" to service.addArea(user(), call.receive()))) }
            delete("/areas/{id}") { service.liftArea(user(), call.id()); call.respond(HttpStatusCode.NoContent) }
            post("/bulletins") { call.respond(HttpStatusCode.Created, mapOf("id" to service.addBulletin(user(), call.receive()))) }
            post("/bulletins/{id}/ack") { service.acknowledge(user(), call.id()); call.respond(HttpStatusCode.NoContent) }
            put("/situation") { service.changeSituation(user(), call.receive()); call.respond(HttpStatusCode.NoContent) }
            post("/drill/{name}") { service.drill(user(), call.parameters["name"]!!); call.respond(HttpStatusCode.NoContent) }
            post("/routes") { user(); call.respond(service.route(call.receive())) }
            post("/simulations") { user(); call.respond(service.simulate(call.receive())) }

            webSocket("/live") {
                val token = call.token
                try { service.user(token) } catch (_: Refused) { close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "login")); return@webSocket }
                val sender = launch { service.changes.collect { send(Json.encodeToString(Change.serializer(), it)) } }
                send("""{"topic":"hello","data":null}""")
                try { for (frame in incoming) { /* the screens only listen */ } } finally { sender.cancel() }
            }
        }
        // Map tiles come from GeoServer, which itself is not reachable from other computers.
        get("/tiles/{layer}/{z}/{x}/{y}") {
            service.user(call.token)
            val layer = call.parameters["layer"]!!
            val (z, x, y) = listOf("z", "x", "y").map { call.parameters[it]?.toIntOrNull() ?: missing("地図") }
            if (layer !in LAYERS || z !in 0..20 || x !in 0 until (1 shl z) || y !in 0 until (1 shl z)) missing("地図")
            val format = if (layer == "hillshade") "png" else "pbf"
            val answer = try { maps.get("$geoserver/gwc/service/tms/1.0.0/shirube:$layer@EPSG:900913@$format/$z/$x/${(1 shl z) - 1 - y}.$format") }
            catch (e: java.io.IOException) { throw Refused(502, "地図サーバーに接続できません") }
            if (answer.status == HttpStatusCode.NotFound || answer.status == HttpStatusCode.BadRequest) return@get call.respond(HttpStatusCode.NoContent) // outside the city
            if (!answer.status.isSuccess()) throw Refused(502, "地図サーバーが応答しません")
            call.response.headers.append(HttpHeaders.CacheControl, "private, max-age=3600")
            call.respondBytes(answer.bodyAsBytes(), if (format == "png") ContentType.Image.PNG else ContentType("application", "vnd.mapbox-vector-tile"))
        }
        if (files != null) staticFiles("/", files) { default("index.html") }
    }
}
