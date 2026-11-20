package com.chargemeter.app.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * DAO behaviour, against a real SQLite instance rather than a mock.
 *
 * Room generates the query implementations, so what is worth testing is not "does insert insert" but
 * the semantics we asked SQLite for and depend on elsewhere: the open-session convention, the
 * cascade that stops orphaned samples accumulating, the cutoff arithmetic in the maintenance
 * queries, and the downsampling keep-list. Those are all easy to get subtly wrong in a `@Query`
 * string, and none of them are checked by the compiler beyond syntax.
 *
 * In-memory database: fast, and no state leaks between tests.
 */
@RunWith(AndroidJUnit4::class)
class ChargeMeterDaoTest {

    private lateinit var db: ChargeMeterDatabase
    private lateinit var sessions: ChargingSessionDao
    private lateinit var samples: BatterySampleDao
    private lateinit var health: HealthEstimateDao
    private lateinit var daily: DailySummaryDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Foreign keys are off by default in raw SQLite, but Room issues
        // `PRAGMA foreign_keys = ON` from its own open callback, so the cascade assertions below
        // exercise the real production configuration with no extra setup.
        db = Room.inMemoryDatabaseBuilder(context, ChargeMeterDatabase::class.java).build()
        sessions = db.chargingSessionDao()
        samples = db.batterySampleDao()
        health = db.healthEstimateDao()
        daily = db.dailySummaryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // --- Sessions ---

    @Test
    fun insertReturnsGeneratedIdAndRoundTrips() = runTest {
        val id = sessions.insert(openSession(startTs = 1_000L, startPct = 42))

        assertThat(id).isGreaterThan(0L)
        val loaded = sessions.getById(id)
        assertThat(loaded).isNotNull()
        assertThat(loaded!!.startPct).isEqualTo(42)
        assertThat(loaded.endTs).isNull()
    }

    @Test
    fun openSessionIsTheOneWithNoEndTimestamp() = runTest {
        val closed = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        sessions.update(sessions.getById(closed)!!.close(endTs = 2_000L, endPct = 80))
        val open = sessions.insert(openSession(startTs = 3_000L, startPct = 50))

        // The "in progress" state is represented by a null endTs rather than a flag column, so this
        // query is the single source of truth for whether a charge is underway.
        assertThat(sessions.getOpenSession()?.id).isEqualTo(open)
    }

    @Test
    fun openSessionReturnsNullWhenEverythingIsClosed() = runTest {
        val id = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        sessions.update(sessions.getById(id)!!.close(endTs = 2_000L, endPct = 80))

        assertThat(sessions.getOpenSession()).isNull()
    }

    @Test
    fun openSessionPrefersTheMostRecentIfSeveralLeaked() = runTest {
        // Shouldn't happen, but a killed process at the wrong moment can leave two open rows. The
        // newest is the live one; the older is stale and gets closed by maintenance.
        sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        val newer = sessions.insert(openSession(startTs = 5_000L, startPct = 30))

        assertThat(sessions.getOpenSession()?.id).isEqualTo(newer)
    }

    @Test
    fun observeCompletedExcludesTheOpenSessionAndSortsNewestFirst() = runTest {
        val first = sessions.insert(openSession(startTs = 1_000L, startPct = 10))
        sessions.update(sessions.getById(first)!!.close(2_000L, 50))
        val second = sessions.insert(openSession(startTs = 3_000L, startPct = 50))
        sessions.update(sessions.getById(second)!!.close(4_000L, 90))
        sessions.insert(openSession(startTs = 9_000L, startPct = 60)) // still charging

        val listed = sessions.observeCompleted(limit = 10).first()

        // History must never show a half-recorded session with no duration or end level.
        assertThat(listed.map { it.id }).containsExactly(second, first).inOrder()
    }

    @Test
    fun observeCompletedHonoursTheLimit() = runTest {
        repeat(5) { i ->
            val id = sessions.insert(openSession(startTs = i * 1_000L, startPct = 10))
            sessions.update(sessions.getById(id)!!.close(i * 1_000L + 500L, 60))
        }

        assertThat(sessions.observeCompleted(limit = 3).first()).hasSize(3)
    }

    @Test
    fun completedCountIgnoresOpenSessions() = runTest {
        val id = sessions.insert(openSession(startTs = 1_000L, startPct = 10))
        sessions.update(sessions.getById(id)!!.close(2_000L, 60))
        sessions.insert(openSession(startTs = 3_000L, startPct = 60))

        assertThat(sessions.observeCompletedCount().first()).isEqualTo(1)
    }

    @Test
    fun getSinceIsInclusiveOfTheBoundary() = runTest {
        sessions.insert(openSession(startTs = 999L, startPct = 10))
        sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        sessions.insert(openSession(startTs = 1_001L, startPct = 30))

        val since = sessions.getSince(1_000L)

        // Off-by-one here would drop or duplicate a session at the edge of a daily rollup window.
        assertThat(since.map { it.startPct }).containsExactly(30, 20)
    }

    @Test
    fun deleteOlderThanKeepsOpenSessionsRegardlessOfAge() = runTest {
        val ancientOpen = sessions.insert(openSession(startTs = 0L, startPct = 10))
        val ancientClosed = sessions.insert(openSession(startTs = 100L, startPct = 10))
        sessions.update(sessions.getById(ancientClosed)!!.close(200L, 60))
        val recent = sessions.insert(openSession(startTs = 10_000L, startPct = 10))
        sessions.update(sessions.getById(recent)!!.close(11_000L, 60))

        val deleted = sessions.deleteOlderThan(cutoff = 5_000L)

        assertThat(deleted).isEqualTo(1)
        // An open session has no endTs to compare against the cutoff, so retention must never
        // delete the charge that is happening right now.
        assertThat(sessions.getById(ancientOpen)).isNotNull()
        assertThat(sessions.getById(ancientClosed)).isNull()
        assertThat(sessions.getById(recent)).isNotNull()
    }

    @Test
    fun closeStaleSessionsZeroesDurationRatherThanInventingOne() = runTest {
        val stale = sessions.insert(openSession(startTs = 1_000L, startPct = 33))
        val live = sessions.insert(openSession(startTs = 50_000L, startPct = 44))

        val closed = sessions.closeStaleSessions(cutoff = 10_000L)

        assertThat(closed).isEqualTo(1)
        val row = sessions.getById(stale)!!
        // endTs = startTs, endPct = startPct: we genuinely do not know when the charge ended, so the
        // session is recorded as zero-length rather than backdated to the cutoff, which would
        // fabricate a charging duration.
        assertThat(row.endTs).isEqualTo(row.startTs)
        assertThat(row.endPct).isEqualTo(row.startPct)
        assertThat(sessions.getById(live)!!.endTs).isNull()
    }

    @Test
    fun observeByIdEmitsNullForAMissingRow() = runTest {
        // The detail screen relies on this to render "session not found" instead of crashing on a
        // stale deep link or an id that was deleted from another screen.
        assertThat(sessions.observeById(-1L).first()).isNull()
    }

    // --- Samples ---

    @Test
    fun samplesRoundTripWithNullableColumnsIntact() = runTest {
        val sessionId = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        // A device with no current-now support writes nulls, and they must survive as nulls: a 0
        // would render as "charger delivering nothing".
        samples.insert(
            BatterySampleEntity(
                sessionId = sessionId,
                ts = 1_100L,
                levelPct = 21,
                currentMa = null,
                voltageMv = null,
                tempC = null,
                powerW = null,
                screenOn = false,
            ),
        )

        val loaded = samples.getForSession(sessionId).single()
        assertThat(loaded.currentMa).isNull()
        assertThat(loaded.voltageMv).isNull()
        assertThat(loaded.tempC).isNull()
        assertThat(loaded.powerW).isNull()
    }

    @Test
    fun samplesForASessionComeBackInChronologicalOrder() = runTest {
        val sessionId = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        // Inserted out of order on purpose: a chart drawn in insertion order would zigzag.
        samples.insertAll(
            listOf(
                sample(sessionId, ts = 3_000L, levelPct = 23),
                sample(sessionId, ts = 1_000L, levelPct = 21),
                sample(sessionId, ts = 2_000L, levelPct = 22),
            ),
        )

        assertThat(samples.getForSession(sessionId).map { it.ts })
            .containsExactly(1_000L, 2_000L, 3_000L).inOrder()
    }

    @Test
    fun deletingASessionCascadesToItsSamples() = runTest {
        val sessionId = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        samples.insertAll((1..5).map { sample(sessionId, ts = it * 1_000L, levelPct = 20 + it) })

        sessions.deleteById(sessionId)

        // Without the cascade, deleting history from the UI would leave thousands of unreachable
        // sample rows growing the database forever.
        assertThat(samples.countForSession(sessionId)).isEqualTo(0)
        assertThat(samples.count()).isEqualTo(0)
    }

    @Test
    fun dischargeSamplesHaveNoSessionAndSurviveSessionDeletion() = runTest {
        val sessionId = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        samples.insert(sample(sessionId, ts = 1_000L, levelPct = 21))
        samples.insert(sample(sessionId = null, ts = 2_000L, levelPct = 20))

        sessions.deleteById(sessionId)

        // Drain samples belong to no session; they drive the screen-on/off drain stats and must not
        // be collateral damage of a cascade.
        assertThat(samples.count()).isEqualTo(1)
        assertThat(samples.getSince(0L).single().sessionId).isNull()
    }

    @Test
    fun screenFilteredQuerySplitsDrainSamples() = runTest {
        samples.insertAll(
            listOf(
                sample(null, ts = 1_000L, levelPct = 90, screenOn = true),
                sample(null, ts = 2_000L, levelPct = 89, screenOn = true),
                sample(null, ts = 3_000L, levelPct = 88, screenOn = false),
            ),
        )

        // Screen-on and screen-off drain are separate figures; conflating them makes both useless.
        assertThat(samples.getSinceByScreen(0L, screenOn = true)).hasSize(2)
        assertThat(samples.getSinceByScreen(0L, screenOn = false)).hasSize(1)
    }

    @Test
    fun retentionDeletesOnlySamplesOlderThanTheCutoff() = runTest {
        samples.insertAll(
            listOf(
                sample(null, ts = 1_000L, levelPct = 90),
                sample(null, ts = 4_999L, levelPct = 89),
                sample(null, ts = 5_000L, levelPct = 88),
                sample(null, ts = 9_000L, levelPct = 87),
            ),
        )

        val deleted = samples.deleteOlderThan(cutoff = 5_000L)

        // Strictly less-than: a sample exactly at the cutoff is inside the retention window.
        assertThat(deleted).isEqualTo(2)
        assertThat(samples.count()).isEqualTo(2)
    }

    @Test
    fun orphanCleanupSparesSamplesThatBelongToASession() = runTest {
        val sessionId = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        samples.insert(sample(sessionId, ts = 1_000L, levelPct = 21))
        samples.insert(sample(null, ts = 1_000L, levelPct = 21))

        val deleted = samples.deleteOrphanedOlderThan(cutoff = 5_000L)

        // Session samples are governed by the session's own retention, not the drain-sample sweep,
        // so an aggressive orphan cleanup must not gut a session's chart.
        assertThat(deleted).isEqualTo(1)
        assertThat(samples.countForSession(sessionId)).isEqualTo(1)
    }

    @Test
    fun downsamplingKeepsExactlyTheNominatedRows() = runTest {
        val sessionId = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        samples.insertAll((1..10).map { sample(sessionId, ts = it * 1_000L, levelPct = 20 + it) })

        val ids = samples.idsForSession(sessionId)
        // Keep every other row, the shape of what DataMaintenanceWorker does to cap DB growth.
        val keep = ids.filterIndexed { index, _ -> index % 2 == 0 }
        val deleted = samples.deleteForSessionExcept(sessionId, keepIds = keep)

        assertThat(deleted).isEqualTo(5)
        assertThat(samples.idsForSession(sessionId)).containsExactlyElementsIn(keep).inOrder()
    }

    @Test
    fun downsamplingWithAnEmptyKeepListClearsTheSession() = runTest {
        // Room expands an empty list to `NOT IN ()`, which SQLite accepts. Worth pinning: if this
        // threw instead, a session with no keepers would crash the maintenance worker.
        val sessionId = sessions.insert(openSession(startTs = 1_000L, startPct = 20))
        samples.insertAll((1..3).map { sample(sessionId, ts = it * 1_000L, levelPct = 20 + it) })

        val deleted = samples.deleteForSessionExcept(sessionId, keepIds = emptyList())

        assertThat(deleted).isEqualTo(3)
        assertThat(samples.countForSession(sessionId)).isEqualTo(0)
    }

    @Test
    fun samplesCannotReferenceAMissingSession() = runTest {
        // The foreign key is what makes the cascade above possible; if the constraint were absent or
        // disabled, garbage session ids would accumulate silently.
        val threw = runCatching {
            samples.insert(sample(sessionId = 9_999L, ts = 1_000L, levelPct = 50))
        }.isFailure

        assertThat(threw).isTrue()
    }

    // --- Health estimates ---

    @Test
    fun healthObservationsAreNewestFirstAndLatestIsTheHead() = runTest {
        health.insert(healthEstimate(ts = 1_000L, healthPct = 95f))
        health.insert(healthEstimate(ts = 2_000L, healthPct = 92f))
        health.insert(healthEstimate(ts = 3_000L, healthPct = 90f))

        assertThat(health.observeRecent(2).first().map { it.healthPct })
            .containsExactly(90f, 92f).inOrder()
        assertThat(health.observeLatest().first()?.healthPct).isEqualTo(90f)
    }

    @Test
    fun getAllReturnsHealthOldestFirstForTrendPlotting() = runTest {
        health.insert(healthEstimate(ts = 3_000L, healthPct = 90f))
        health.insert(healthEstimate(ts = 1_000L, healthPct = 95f))

        // Export and trend charts read left to right, so this query is deliberately ascending while
        // the UI list query is descending.
        assertThat(health.getAll().map { it.ts }).containsExactly(1_000L, 3_000L).inOrder()
    }

    @Test
    fun latestHealthIsNullBeforeAnyEstimateExists() = runTest {
        // Insights shows a "not enough data yet" state rather than 0% health.
        assertThat(health.observeLatest().first()).isNull()
    }

    @Test
    fun healthRetentionUsesTheSameStrictCutoff() = runTest {
        health.insert(healthEstimate(ts = 1_000L, healthPct = 95f))
        health.insert(healthEstimate(ts = 5_000L, healthPct = 93f))

        assertThat(health.deleteOlderThan(cutoff = 5_000L)).isEqualTo(1)
        assertThat(health.getAll()).hasSize(1)
    }

    // --- Daily summaries ---

    @Test
    fun upsertReplacesTheSameDayInPlace() = runTest {
        daily.upsert(dailySummary(date = "2026-08-10", cycles = 0.5f))
        daily.upsert(dailySummary(date = "2026-08-10", cycles = 1.25f))

        // The rollup worker recomputes today's row repeatedly as the day progresses; without REPLACE
        // this would either fail on the primary key or leave duplicate days.
        assertThat(daily.getAll()).hasSize(1)
        assertThat(daily.getByDate("2026-08-10")!!.cycles).isEqualTo(1.25f)
    }

    @Test
    fun summariesSortLexicographicallyWhichIsAlsoChronologically() = runTest {
        daily.upsert(dailySummary(date = "2026-08-09", cycles = 1f))
        daily.upsert(dailySummary(date = "2026-08-10", cycles = 1f))
        daily.upsert(dailySummary(date = "2026-09-01", cycles = 1f))

        // The ISO date string key is chosen precisely so the primary key ordering is the display
        // ordering, with no timezone arithmetic anywhere.
        assertThat(daily.observeRecent(2).first().map { it.date })
            .containsExactly("2026-09-01", "2026-08-10").inOrder()
        assertThat(daily.getAll().first().date).isEqualTo("2026-08-09")
    }

    @Test
    fun summaryRetentionComparesDateStrings() = runTest {
        daily.upsert(dailySummary(date = "2026-07-01", cycles = 1f))
        daily.upsert(dailySummary(date = "2026-08-01", cycles = 1f))

        assertThat(daily.deleteOlderThan(cutoffDate = "2026-08-01")).isEqualTo(1)
        assertThat(daily.getAll().map { it.date }).containsExactly("2026-08-01")
    }

    @Test
    fun missingDayIsNullRatherThanAnEmptySummary() = runTest {
        assertThat(daily.getByDate("2026-01-01")).isNull()
    }

    // --- Fixtures ---

    private fun openSession(startTs: Long, startPct: Int) = ChargingSessionEntity(
        startTs = startTs,
        startPct = startPct,
        chargeType = "AC",
    )

    private fun ChargingSessionEntity.close(endTs: Long, endPct: Int) =
        copy(endTs = endTs, endPct = endPct)

    private fun sample(
        sessionId: Long?,
        ts: Long,
        levelPct: Int,
        screenOn: Boolean = false,
    ) = BatterySampleEntity(
        sessionId = sessionId,
        ts = ts,
        levelPct = levelPct,
        currentMa = 1500f,
        voltageMv = 4200,
        tempC = 31f,
        powerW = 6.3f,
        screenOn = screenOn,
    )

    private fun healthEstimate(ts: Long, healthPct: Float) = HealthEstimateEntity(
        ts = ts,
        measuredCapacityMah = 4000f * healthPct / 100f,
        designCapacityMah = 4000f,
        healthPct = healthPct,
        sourceSessionId = null,
    )

    private fun dailySummary(date: String, cycles: Float) = DailySummaryEntity(
        date = date,
        screenOnDrainPctPerHr = 12f,
        screenOffDrainPctPerHr = 1.5f,
        cycles = cycles,
        avgTempC = 30f,
        maxTempC = 38f,
        chargeSessions = 2,
        energyAddedMah = 3200f,
    )
}
