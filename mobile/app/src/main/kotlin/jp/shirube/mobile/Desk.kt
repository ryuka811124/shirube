package jp.shirube.mobile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.time.Instant
import java.util.UUID

enum class Page(val title: String) { HOME("いま"), SHELTERS("避難所"), REPORT("被害報告") }

/** What the screens show. All calls to the server run on [background]; [later] asks Android to send when the network is back. */
class Desk(private val api: Api, private val outbox: Outbox, private val background: (() -> Unit) -> Unit, private val later: () -> Unit, token: String?, private val keep: (String?) -> Unit) {
    var token by mutableStateOf(token); private set
    var page by mutableStateOf(Page.HOME)
    var state by mutableStateOf<FieldState?>(null); private set
    var here by mutableStateOf(START); private set
    /** False until the phone has told where it is: distances then count from the middle of the city, and no report can be sent. */
    var located by mutableStateOf(false); private set
    var route by mutableStateOf<Pair<Shelter, RouteAnswer>?>(null)
    var offline by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)
    var problem by mutableStateOf<String?>(null)
    var waiting by mutableStateOf(outbox.all()); private set
    var busy by mutableStateOf(false); private set

    private fun work(job: () -> Unit) {
        busy = true; message = null; problem = null
        background {
            try { job(); offline = false } catch (_: IOException) { offline = true } catch (e: Rejected) { if (e.status == 401 && token != null) logout(); problem = e.message } finally { busy = false }
        }
    }

    fun login(name: String, password: String) = work { val t = api.login(name.trim(), password); keep(t); token = t; state = api.state(t) }
    fun locate(at: Point?) { if (at == null) problem = "現在地がまだ分かりません" else { here = at; located = true; problem = null } }
    fun logout() { keep(null); token = null; state = null; route = null }
    fun refresh() { val t = token ?: return; work { outbox.send(api, t); waiting = outbox.all(); state = api.state(t) } }
    fun findRoute(shelter: Shelter) { val t = token ?: return; work { route = shelter to api.route(t, here, shelter.id) } }

    fun report(kind: String, severity: Int, body: String) {
        val t = token ?: return
        if (!located) return
        outbox.add(NewReport(UUID.randomUUID().toString(), kind, severity, body.trim(), here.lon, here.lat, Instant.now().toString()))
        waiting = outbox.all()
        page = Page.HOME
        work {
            val sent = outbox.send(api, t)
            waiting = outbox.all()
            if (sent) message = "本部に届きました" else { later(); throw IOException("waiting") }
        }
    }
    fun discard(key: String) { outbox.remove(key); waiting = outbox.all() }

    companion object { /** The middle of the invented city, until the phone knows where it is. */ val START = Point(142.0, 33.4915) }
}
