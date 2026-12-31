package jp.shirube

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.system.exitProcess

private fun setting(name: String, default: String) = System.getenv(name)?.takeIf { it.isNotBlank() } ?: default

fun main(args: Array<String>) {
    val url = System.getenv("SHIRUBE_DATABASE") ?: run { System.err.println("SHIRUBE_DATABASE が設定されていません"); exitProcess(1) }
    val db = Db(url)
    when (args.firstOrNull()) {
        "seed" -> runBlocking { seed(db, setting("SHIRUBE_DEMO_PASSWORD", "shirube-demo")); db.close(); println("初期データを登録しました") }
        null, "serve" -> {
            val service = Service(db, setting("SHIRUBE_UNIT_SPEED", "12").toDouble())
            runBlocking { service.load() }
            val port = setting("SHIRUBE_PORT", "8024").toInt()
            val files = File(setting("SHIRUBE_WEB", "../web/dist")).takeIf { it.isDirectory }
            println("Shirube: http://localhost:$port（道路 ${service.graph.roads.size} 区間）")
            embeddedServer(CIO, port = port, host = "127.0.0.1") {
                shirube(service, setting("SHIRUBE_GEOSERVER", "http://127.0.0.1:8094/geoserver"), files, setting("SHIRUBE_HOSTS", "localhost,127.0.0.1").split(',').toSet())
            }.start(wait = true)
        }
        else -> { System.err.println("使い方: serve | seed"); exitProcess(1) }
    }
}
