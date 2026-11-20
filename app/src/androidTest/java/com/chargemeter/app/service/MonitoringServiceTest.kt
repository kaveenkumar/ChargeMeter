package com.chargemeter.app.service

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.ServiceTestRule
import com.chargemeter.app.notification.NotificationIds
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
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
 *  - the service starts, injects its Hilt dependencies, and survives being bound (a failed
 *    injection or a missing channel manifests as a crash during startup, so a clean bind is a real
 *    signal);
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

    @get:Rule(order = 1)
    val serviceRule = ServiceTestRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        hiltRule.inject()
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun serviceStartsAndBindsWithDependenciesInjected() {
        // bindService returns only once onCreate has completed. Since onCreate does the Hilt field
        // injection, channel creation and startForeground call, reaching this line at all means all
        // three succeeded -- any of them throwing would surface as a failure here.
        serviceRule.startService(Intent(context, MonitoringService::class.java))

        assertThat(awaitOngoingNotification()).isTrue()
    }

    @Test
    fun servicePostsTheOngoingNotificationOnTheCorrectId() {
        serviceRule.startService(Intent(context, MonitoringService::class.java))
        awaitOngoingNotification()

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
        repeat(3) { serviceRule.startService(Intent(context, MonitoringService::class.java)) }
        awaitOngoingNotification()

        val ongoingCount = notificationManager().activeNotifications
            .count { it.id == NotificationIds.ONGOING }
        assertThat(ongoingCount).isEqualTo(1)
    }

    @Test
    fun stopActionTearsDownTheServiceAndItsNotification() {
        serviceRule.startService(Intent(context, MonitoringService::class.java))
        awaitOngoingNotification()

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
