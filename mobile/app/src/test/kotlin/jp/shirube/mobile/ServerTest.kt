package jp.shirube.mobile

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import kotlin.test.*

/** The app's client against the running server; scripts/mobile.sh starts one with its own database. */
class ServerTest {
    private val url = System.getenv("SHIRUBE_URL").orEmpty()

    @Test fun `client and server understand each other`() {
        assumeTrue("no server given", url.isNotEmpty())
        val api = HttpApi(url)
        assertEquals(401, assertFailsWith<Rejected> { api.login("dantai", "wrong") }.status)
        val token = api.login("dantai", "shirube-demo")
        val state = api.state(token)
        assertEquals(16, state.shelters.size)
        val shelter = state.shelters.first { it.name == "若葉台中学校" }
        val answer = api.route(token, Desk.START, shelter.id)
        assertTrue(answer.ways.isNotEmpty()); assertEquals("若葉台中学校", answer.ways.first().goal)
        val report = NewReport(UUID.randomUUID().toString(), "road", 2, "接続の試験", Desk.START.lon, Desk.START.lat, java.time.Instant.now().toString())
        api.report(token, report); api.report(token, report)
        assertEquals(422, assertFailsWith<Rejected> { api.report(token, report.copy(key = "other", lon = 141.99, lat = 33.4655)) }.status)
    }
}
