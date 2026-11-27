package com.chargemeter.app.service

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chargemeter.app.notification.NotificationIds
import com.chargemeter.app.di.AppScope
import com.chargemeter.app.data.db.ChargeMeterDatabase
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Foreground-service lifecycle.
 *
 * What is actually verifiable in an instrumentation test, and what these assertions cover:
 *
 *  - the started service injects its Hilt dependencies and posts its foreground notification;
 *    no binder is expected: production onBind deliberately returns null;
 *  - it promotes itself to the foreground with the declared `specialUse` type inside the platform's
 *    ~5 s window -- if `startForeground` were late or the type mismatched the manifest, the platform
 *    would kill or refuse the service, so an ongoing notification being present afterwards is the
 *    observable proof;
 *  - the STOP action tears it down, and the ongoing notification goes with it;
 *  - repeated starts are idempotent, which matters because power-connect broadcasts, boot and the
 *    settings toggle can all race to start it.
 *
 * What is deliberately *not* asserted here: sampling cadence and wake-lock behaviour. Both depend on
 * the physical charge state of the test device, which a test cannot control, so pinning them would
 * produce a suite that passes on a plugged-in emulator and fails on a laptop running on battery. The
 * cadence arithmetic is unit-tested instead, where the inputs can be dictated.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class MonitoringServiceTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @Inject @AppScope lateinit var appScope: CoroutineScope
    @Inject lateinit var database: ChargeMeterDatabase

    @Inject lateinit var repository: com.chargemeter.app.domain.repository.BatteryRepository
    @Inject lateinit var settings: com.chargemeter.app.data.settings.SettingsRepository
    @Inject lateinit var tracker: com.chargemeter.app.domain.session.ChargingSessionTracker

    private lateinit var context: Context

    @Before
    fun setUp() {
        hiltRule.inject()
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        try {
            context.stopService(Intent(context, MonitoringService::class.java))
            assertThat(awaitOngoingNotificationGone()).isTrue()
        } finally {
            // Hilt creates a new singleton component for each test. Release the previous
            // component's DataStore scope before another instance opens the same file.
            runBlocking { appScope.coroutineContext[Job]?.cancelAndJoin() }
            database.close()
        }
    }

    @Test
    fun startedServicePostsNotificationWithDependenciesInjected() {
        // This is a started service, not a bound service. ServiceTestRule.startService also
        // binds internally, so it times out despite a healthy service with onBind == null.
        context.startService(Intent(context, MonitoringService::class.java))

        assertThat(awaitOngoingNotification()).isTrue()
    }

    @Test
    fun servicePostsTheOngoingNotificationOnTheCorrectId() {
        context.startService(Intent(context, MonitoringService::class.java))
        assertThat(awaitOngoingNotification()).isTrue()

        val active = notificationManager().activeNotifications
        val ongoing = active.firstOrNull { it.id == NotificationIds.ONGOING }

        assertThat(ongoing).isNotNull()
        // The stop action is the user's escape hatch from a service that samples continuously; it
        // being present is a policy requirement as much as a UX one.
        assertThat(ongoing!!.notification.actions).isNotEmpty()
    }

    @Test
    fun repeatedStartsAreIdempotent() {
        // Power-connect, boot, and the settings toggle can all fire at once. A second start must
        // reuse the running instance rather than stacking notifications or duplicating the sampler.
        repeat(3) { context.startService(Intent(context, MonitoringService::class.java)) }
        assertThat(awaitOngoingNotification()).isTrue()

        val ongoingCount = notificationManager().activeNotifications
            .count { it.id == NotificationIds.ONGOING }
        assertThat(ongoingCount).isEqualTo(1)
    }

    @Test
    fun stopActionTearsDownTheServiceAndItsNotification() {
        context.startService(Intent(context, MonitoringService::class.java))
        assertThat(awaitOngoingNotification()).isTrue()

        context.startService(
            Intent(context, MonitoringService::class.java).setAction(MonitoringService.ACTION_STOP),
        )

        // stopMonitoring writes the setting and closes the session before stopSelf, so teardown is
        // asynchronous; poll rather than asserting immediately.
        assertThat(awaitOngoingNotificationGone()).isTrue()
    }

    @Test
    fun companionStopIsSafeWhenNothingIsRunning() {
        // The settings toggle and the boot receiver both call stop() unconditionally. A stop with no
        // running service must be a no-op, not a crash.
        MonitoringService.stop(context)
        MonitoringService.stop(context)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertThat(awaitOngoingNotificationGone()).isTrue()
    }

    @Test
    fun dashboardHidesSessionWhenDisabledBeforeTrackerCleanup() = runBlocking {
        // Reproduce the race without relying on service timing: the setting changes while the
        // tracker deliberately still holds an open session and no new battery sample arrives.
        val sample = com.chargemeter.app.domain.model.BatterySnapshot.Unknown.copy(
            timestamp = System.currentTimeMillis(), levelPct = 79,
            plugged = com.chargemeter.app.domain.model.PlugType.AC,
            status = com.chargemeter.app.domain.model.ChargeStatus.CHARGING,
            currentMa = 2f, voltageMv = 4100,
        )
        val store = androidx.lifecycle.ViewModelStore()
        var collector: Job? = null
        try {
            settings.setMonitoringEnabled(true)
            tracker.onSnapshot(sample, true)
            repository.publish(sample)
            val vm = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                com.chargemeter.app.ui.dashboard.DashboardViewModel(context, repository, settings, tracker)
                    .also { store.put("dashboard", it) }
            }
            collector = launch { vm.uiState.collect {} }
            kotlinx.coroutines.withTimeout(5_000) {
                vm.uiState.first { it.monitoringEnabled && it.liveSession != null }
            }
            settings.setMonitoringEnabled(false)
            val stopped = kotlinx.coroutines.withTimeout(5_000) {
                vm.uiState.first { !it.monitoringEnabled }
            }
            assertThat(tracker.liveSessionStats()).isNotNull()
            assertThat(stopped.liveSession).isNull()
        } finally {
            collector?.cancelAndJoin()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { store.clear() }
            tracker.onServiceStopping()
            settings.setMonitoringEnabled(false)
        }
    }

    private fun notificationManager(): NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    /** Polls for the ongoing notification, since startForeground lands on the main thread. */
    private fun awaitOngoingNotification(): Boolean = poll {
        notificationManager().activeNotifications.any { it.id == NotificationIds.ONGOING }
    }

    private fun awaitOngoingNotificationGone(): Boolean = poll {
        notificationManager().activeNotifications.none { it.id == NotificationIds.ONGOING }
    }

    private fun poll(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(POLL_INTERVAL_MS)
        }
        return condition()
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
        const val POLL_INTERVAL_MS = 100L
    }
}
