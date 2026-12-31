package jp.shirube.mobile

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.test.*

/** A server that can be out of reach, or lose its answer after it has stored the report. */
class FakeServer : Api {
    enum class Net { UP, DOWN, ANSWER_LOST }
    var net = Net.UP
    var refuse: String? = null
    val stored = LinkedHashMap<String, NewReport>()
    var calls = 0
    var state = FieldState(Situation("normal", "none", "平常体制"), emptyList(), emptyList())
    var route = RouteAnswer(emptyList())
    private fun reach() { if (net == Net.DOWN) throw IOException("no network") }
    override fun login(login: String, password: String): String { reach(); if (password != "ok") throw Rejected(401, "ユーザー名またはパスワードが違います"); return "token" }
    override fun state(token: String): FieldState { reach(); return state }
    override fun route(token: String, from: Point, shelter: Int?): RouteAnswer { reach(); return route }
    override fun report(token: String, report: NewReport) {
        calls++; reach()
        refuse?.let { if (it in report.body) throw Rejected(422, "市内の陸地を選んでください") }
        stored.putIfAbsent(report.key, report)
        if (net == Net.ANSWER_LOST) throw IOException("answer lost")
    }
}

class OutboxTest {
    @get:Rule val folder = TemporaryFolder()
    private fun report(key: String, body: String = "道路が冠水") = NewReport(key, "flood", 2, body, 142.0, 33.49, "2026-12-31T00:00:00Z")
    private val file by lazy { File(folder.root, "reports.json") }

    @Test fun `reports survive without network and after a restart, and arrive in order`() {
        val server = FakeServer().apply { net = FakeServer.Net.DOWN }
        Outbox(file).apply { for (n in 1..3) add(report("k$n")); assertFalse(send(server, "t")) }
        assertEquals(1, server.calls, "after the first failure the others wait")
        val restarted = Outbox(file)
        assertEquals(listOf("k1", "k2", "k3"), restarted.all().map { it.report.key })
        server.net = FakeServer.Net.UP
        assertTrue(restarted.send(server, "t"))
        assertEquals(listOf("k1", "k2", "k3"), server.stored.keys.toList())
        assertTrue(Outbox(file).all().isEmpty())
    }

    @Test fun `a lost answer never doubles a report`() {
        val server = FakeServer().apply { net = FakeServer.Net.ANSWER_LOST }
        val box = Outbox(file).apply { add(report("k1")) }
        repeat(3) { assertFalse(box.send(server, "t")) }
        server.net = FakeServer.Net.UP
        assertTrue(box.send(server, "t"))
        assertEquals(1, server.stored.size); assertEquals(4, server.calls)
    }

    @Test fun `a refused report is kept with the reason and does not hold up the others`() {
        val server = FakeServer().apply { refuse = "海" }
        val box = Outbox(file).apply { add(report("k1", "海の上")); add(report("k2")) }
        assertTrue(box.send(server, "t"))
        assertEquals("市内の陸地を選んでください", box.all().single().problem)
        assertEquals(setOf("k2"), server.stored.keys)
        box.remove("k1"); assertTrue(box.all().isEmpty())
    }

    @Test fun `a damaged file does not stop the app`() { file.writeText("[{\"rep"); assertTrue(Outbox(file).all().isEmpty()); Outbox(file).add(report("k9")); assertEquals(1, Outbox(file).all().size) }

    @Test fun `the nearest usable shelter comes first`() {
        fun s(id: Int, lon: Double, status: String = "open", people: Int = 0, deep: Double = 0.0) = Shelter(id, "$id", 100, people, status, Point(lon, 33.49), "", false, false, false, false, depthL1 = deep)
        val state = FieldState(Situation("flood", "flood_l1", ""), listOf(s(1, 142.03), s(2, 142.001, "closed"), s(3, 142.002, deep = 1.0), s(4, 142.004, people = 100), s(5, 142.01)), emptyList())
        assertEquals(listOf(5, 1, 4), state.sheltersFrom(Point(142.0, 33.49)).map { it.id })
    }
}
