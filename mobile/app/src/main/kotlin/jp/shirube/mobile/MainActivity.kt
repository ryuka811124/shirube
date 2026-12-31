package jp.shirube.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.*
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ShirubeApp : Application() {
    private val settings by lazy { getSharedPreferences("session", MODE_PRIVATE) }
    val api: Api by lazy { HttpApi(BuildConfig.SERVER) }
    val outbox by lazy { Outbox(File(filesDir, "reports.json")) }
    var token: String?
        get() = settings.getString("token", null)
        set(value) { settings.edit().putString("token", value).apply() }

    private val worker = Executors.newSingleThreadExecutor()
    val desk by lazy { Desk(api, outbox, { worker.execute(it) }, ::sendLater, token) { token = it } }

    /** Android runs this when a network is available, even if the app has been closed. */
    private fun sendLater() {
        WorkManager.getInstance(this).enqueueUniqueWork("reports", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<SendReports>()
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }
}

class SendReports(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        val app = applicationContext as ShirubeApp
        val token = app.token ?: return Result.success() // signed out: the reports wait for the next login
        return if (app.outbox.send(app.api, token)) Result.success() else Result.retry()
    }
}

class MainActivity : ComponentActivity() {
    private val app get() = application as ShirubeApp
    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (it.values.any { yes -> yes }) locate() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { App(app.desk) { if (allowed()) locate() else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) } }
    }

    override fun onStart() { super.onStart(); app.desk.refresh(); if (allowed()) locate() }

    private fun allowed() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission") // allowed() has been asked before
    private fun locate() {
        val manager = getSystemService(LocationManager::class.java)
        val last = manager.getProviders(true).mapNotNull(manager::getLastKnownLocation).maxByOrNull { it.time }
        app.desk.locate(last?.let { Point(it.longitude, it.latitude) })
    }
}
