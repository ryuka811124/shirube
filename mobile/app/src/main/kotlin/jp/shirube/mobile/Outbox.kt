package jp.shirube.mobile

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable data class Waiting(val report: NewReport, val problem: String? = null)

/**
 * Reports are written to the phone first and then sent. During a disaster the network comes and goes: a report
 * stays here until the server has confirmed it. Its key never changes, so sending it twice stores it once.
 */
class Outbox(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized fun all(): List<Waiting> = if (file.exists()) runCatching { json.decodeFromString<List<Waiting>>(file.readText()) }.getOrElse { emptyList() } else emptyList()

    /** First into a second file, then renamed: a flat battery in the middle never leaves half a list. */
    private fun save(list: List<Waiting>) {
        val next = File(file.path + ".new")
        next.writeText(json.encodeToString(list))
        if (!next.renameTo(file)) throw IOException("cannot store the reports")
    }

    @Synchronized fun add(report: NewReport) = save(all().filter { it.report.key != report.key } + Waiting(report))
    @Synchronized fun remove(key: String) = save(all().filter { it.report.key != key })
    @Synchronized private fun refuse(key: String, why: String) = save(all().map { if (it.report.key == key) it.copy(problem = why) else it })

    /** Sends what is waiting, the oldest first. Returns true when nothing that could still go is left. */
    fun send(api: Api, token: String): Boolean {
        for (w in all()) {
            if (w.problem != null) continue
            try { api.report(token, w.report); remove(w.report.key) }
            catch (_: IOException) { return false }
            catch (e: Rejected) { if (e.status == 401) return false; refuse(w.report.key, e.message ?: "受け付けられませんでした") }
        }
        return true
    }
}
