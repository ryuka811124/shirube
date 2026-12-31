package jp.shirube.mobile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** The server answered, and the answer was no. Trying again would not help. */
class Rejected(val status: Int, message: String) : Exception(message)

interface Api {
    @Throws(IOException::class) fun login(login: String, password: String): String
    @Throws(IOException::class) fun state(token: String): FieldState
    @Throws(IOException::class) fun route(token: String, from: Point, shelter: Int?): RouteAnswer
    @Throws(IOException::class) fun report(token: String, report: NewReport)
}

class HttpApi(private val server: String) : Api {
    private val json = Json { ignoreUnknownKeys = true }

    private fun call(method: String, path: String, token: String?, body: String? = null): String {
        val c = URI("$server/api$path").toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 6000
            c.readTimeout = 12000
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (status in 200..299) return text
            // The server is there but cannot work now: like no connection, worth another try later.
            if (status >= 500 || status == 429) throw IOException("HTTP $status")
            val message = runCatching { json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.content }.getOrNull()
            throw Rejected(status, message ?: "処理できませんでした")
        } finally { c.disconnect() }
    }

    override fun login(login: String, password: String): String =
        json.parseToJsonElement(call("POST", "/login?token=1", null, buildJsonObject { put("login", login); put("password", password) }.toString())).jsonObject.getValue("token").jsonPrimitive.content

    override fun state(token: String): FieldState = json.decodeFromString(call("GET", "/state", token))

    override fun route(token: String, from: Point, shelter: Int?): RouteAnswer = json.decodeFromString(call("POST", "/routes", token, buildJsonObject {
        putJsonObject("from") { put("lon", from.lon); put("lat", from.lat) }
        put("shelterId", shelter)
        put("travel", "walk")
    }.toString()))

    override fun report(token: String, report: NewReport) { call("POST", "/reports", token, json.encodeToString(NewReport.serializer(), report)) }
}
