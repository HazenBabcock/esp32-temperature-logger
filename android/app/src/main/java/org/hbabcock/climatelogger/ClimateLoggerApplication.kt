package org.hbabcock.climatelogger

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

class ClimateLoggerApplication : Application() {
    lateinit var repository: ClimateRepository
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var setupController: DeviceSetupController
        private set

    override fun onCreate() {
        super.onCreate()
        repository = ClimateRepository(ClimateDatabase(this), NtfyClient())
        settings = AppSettings(this)
        setupController = DeviceSetupController(this, repository)
        scheduleBackgroundFetch()
    }

    /**
     * Fetches every device's topic every few hours while there's a network. With 24
     * repeated readings per message and ntfy.sh keeping messages for about 12 hours,
     * any fetch within 36 hours of the last one leaves no gap.
     */
    private fun scheduleBackgroundFetch() {
        val request = PeriodicWorkRequestBuilder<FetchWorker>(BACKGROUND_FETCH_INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork(BACKGROUND_FETCH_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    companion object {
        const val BACKGROUND_FETCH_INTERVAL_HOURS = 3L
        const val BACKGROUND_FETCH_WORK_NAME = "fetch-readings"
    }
}

class FetchWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        (applicationContext as ClimateLoggerApplication).repository.refreshAll()
        // Fetch problems are recorded per device and shown in the app; a retry storm
        // wouldn't help, so the next periodic run is the retry.
        return Result.success()
    }
}

/** The app's settings, kept in SharedPreferences. */
class AppSettings(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val temperatureUnitState = MutableStateFlow(
        TemperatureUnit.entries.firstOrNull { it.name == preferences.getString(TEMPERATURE_UNIT_KEY, null) }
            ?: TemperatureUnit.FAHRENHEIT,
    )
    val temperatureUnit: StateFlow<TemperatureUnit> = temperatureUnitState.asStateFlow()

    fun setTemperatureUnit(unit: TemperatureUnit) {
        preferences.edit { putString(TEMPERATURE_UNIT_KEY, unit.name) }
        temperatureUnitState.value = unit
    }

    private companion object {
        const val TEMPERATURE_UNIT_KEY = "temperature_unit"
    }
}
