package com.chargemeter.app.data.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.chargemeter.app.data.db.BatterySampleEntity
import com.chargemeter.app.data.db.ChargingSessionEntity
import com.chargemeter.app.data.db.DailySummaryEntity
import com.chargemeter.app.data.db.HealthEstimateEntity
import com.chargemeter.app.domain.repository.BatteryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class ExportFormat(val extension: String, val mimeType: String) {
    CSV("csv", "text/csv"),
    JSON("json", "application/json"),
}

/** Where the export landed, plus a shareable URI. */
data class ExportResult(
    val uri: Uri,
    val fileName: String,
    val sessionCount: Int,
    val sampleCount: Int,
)

/**
 * Exports recorded data as CSV or JSON and hands back a FileProvider URI.
 *
 * Two rules this file exists to enforce:
 *
 *  1. **Everything numeric is formatted with [Locale.US].** The display formatters elsewhere are
 *     deliberately locale-aware, but a machine-readable file must not be: on a German or French
 *     locale the default decimal separator is a comma, which would turn every CSV row into garbage
 *     with shifted columns. This is the single most common way an export feature silently breaks.
 *  2. **Files are written only under `cacheDir/exports`,** which is the sole path exposed by
 *     `file_paths.xml`. A share target therefore receives access to one export file and cannot
 *     traverse to the database or preferences.
 *
 * JSON is hand-written rather than pulled from a serialisation library. The schema is four flat
 * tables, the field set is fixed, and adding kotlinx.serialization plus its plugin for that would
 * be more moving parts than the problem justifies. All strings go through [jsonEscape].
 */
@Singleton
class DataExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: BatteryRepository,
) {

    /**
     * Serialises every table to a single file and returns a shareable URI.
     *
     * The output is *streamed* row by row straight into the destination file's [java.io.BufferedWriter]:
     * an earlier version built the entire document as a `StringBuilder`, called `toString()` on it,
     * then let `writeText` copy that into a UTF-8 `ByteArray` -- three full-size copies of the
     * serialised data live at once, on top of the entity lists, which is enough to OOM a low-RAM
     * device from a button innocently labelled "Export". Writing incrementally keeps only an ~8 KB
     * buffer plus one transient row string resident.
     *
     * One bound remains: the four `repository.*` calls each materialise their whole table as an
     * in-memory entity list before the first byte is written. Removing that would need a paged /
     * cursor-backed DAO query, which is out of scope for this change; the streaming above already
     * eliminates the three redundant copies, which were the dominant term.
     */
    suspend fun export(format: ExportFormat): ExportResult = withContext(Dispatchers.IO) {
        val sessions = repository.allSessions()
        val samples = repository.samplesSince(0L)
        val health = repository.allHealthEstimates()
        val daily = repository.allDailySummaries()

        val stamp = SimpleDateFormat(FILE_STAMP_PATTERN, Locale.US).format(Date())
        val fileName = "chargemeter-export-$stamp.${format.extension}"

        val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        // Clear previous exports so the cache does not accumulate copies the user never shared.
        dir.listFiles()?.forEach { it.delete() }

        val file = File(dir, fileName)
        // bufferedWriter() defaults to UTF-8, matching the byte encoding the old writeText() produced.
        file.bufferedWriter().use { writer ->
            when (format) {
                ExportFormat.CSV -> writeCsv(writer, sessions, samples, health, daily)
                ExportFormat.JSON -> writeJson(writer, sessions, samples, health, daily)
            }
        }

        ExportResult(
            uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
            fileName = fileName,
            sessionCount = sessions.size,
            sampleCount = samples.size,
        )
    }

    /** A share sheet intent with read permission granted for exactly this one URI. */
    fun shareIntent(result: ExportResult, format: ExportFormat): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, result.uri)
            putExtra(Intent.EXTRA_SUBJECT, result.fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    // --- CSV ---

    /**
     * One file containing all four tables, each preceded by a `# table` marker and its own header
     * row. Not strictly RFC 4180 -- that format has no concept of multiple tables -- but every
     * spreadsheet tool imports it, and a single file is far easier for a user to attach to a bug
     * report than four.
     */
    private fun writeCsv(
        out: Appendable,
        sessions: List<ChargingSessionEntity>,
        samples: List<BatterySampleEntity>,
        health: List<HealthEstimateEntity>,
        daily: List<DailySummaryEntity>,
    ) = with(out) {
        appendLine("# ChargeMeter export")
        appendLine("# generated,${isoUtc(System.currentTimeMillis())}")
        appendLine("# timestamps are ISO-8601 UTC; ts_millis is Unix epoch milliseconds")
        appendLine()

        appendLine("# table,charging_session")
        appendLine(
            "id,start_iso,start_millis,end_iso,end_millis,start_pct,end_pct,charge_type," +
                "avg_current_ma,peak_current_ma,avg_power_w,peak_power_w,max_temp_c," +
                "energy_added_mah,energy_added_wh,start_charge_counter_mah,end_charge_counter_mah",
        )
        sessions.forEach { s ->
            appendLine(
                listOf(
                    s.id.toString(),
                    isoUtc(s.startTs),
                    s.startTs.toString(),
                    s.endTs?.let { isoUtc(it) }.orEmpty(),
                    s.endTs?.toString().orEmpty(),
                    s.startPct.toString(),
                    s.endPct?.toString().orEmpty(),
                    csvField(s.chargeType),
                    num(s.avgCurrentMa),
                    num(s.peakCurrentMa),
                    num(s.avgPowerW),
                    num(s.peakPowerW),
                    num(s.maxTempC),
                    num(s.energyAddedMah),
                    num(s.energyAddedWh),
                    num(s.startChargeCounterMah),
                    num(s.endChargeCounterMah),
                ).joinToString(","),
            )
        }
        appendLine()

        appendLine("# table,battery_sample")
        appendLine("id,session_id,ts_iso,ts_millis,level_pct,current_ma,voltage_mv,temp_c,power_w,screen_on")
        samples.forEach { s ->
            appendLine(
                listOf(
                    s.id.toString(),
                    s.sessionId?.toString().orEmpty(),
                    isoUtc(s.ts),
                    s.ts.toString(),
                    s.levelPct.toString(),
                    num(s.currentMa),
                    s.voltageMv?.toString().orEmpty(),
                    num(s.tempC),
                    num(s.powerW),
                    s.screenOn.toString(),
                ).joinToString(","),
            )
        }
        appendLine()

        appendLine("# table,health_estimate")
        appendLine("id,ts_iso,ts_millis,measured_capacity_mah,design_capacity_mah,health_pct,source_session_id")
        health.forEach { h ->
            appendLine(
                listOf(
                    h.id.toString(),
                    isoUtc(h.ts),
                    h.ts.toString(),
                    num(h.measuredCapacityMah),
                    num(h.designCapacityMah),
                    num(h.healthPct),
                    h.sourceSessionId?.toString().orEmpty(),
                ).joinToString(","),
            )
        }
        appendLine()

        appendLine("# table,daily_summary")
        appendLine(
            "date,screen_on_drain_pct_per_hr,screen_off_drain_pct_per_hr,cycles,avg_temp_c," +
                "max_temp_c,charge_sessions,energy_added_mah",
        )
        daily.forEach { d ->
            appendLine(
                listOf(
                    csvField(d.date),
                    num(d.screenOnDrainPctPerHr),
                    num(d.screenOffDrainPctPerHr),
                    num(d.cycles),
                    num(d.avgTempC),
                    num(d.maxTempC),
                    d.chargeSessions.toString(),
                    num(d.energyAddedMah),
                ).joinToString(","),
            )
        }
    }

    // --- JSON ---

    private fun writeJson(
        out: Appendable,
        sessions: List<ChargingSessionEntity>,
        samples: List<BatterySampleEntity>,
        health: List<HealthEstimateEntity>,
        daily: List<DailySummaryEntity>,
    ) = with(out) {
        appendLine("{")
        appendLine("""  "format": "chargemeter-export-v1",""")
        appendLine("""  "generatedAt": "${isoUtc(System.currentTimeMillis())}",""")
        appendLine("""  "sessions": [""")
        sessions.forEachIndexed { index, s ->
            append("    {")
            append(""""id":${s.id},""")
            append(""""startTs":${s.startTs},""")
            append(""""startIso":"${isoUtc(s.startTs)}",""")
            append(""""endTs":${jsonNum(s.endTs)},""")
            append(""""startPct":${s.startPct},""")
            append(""""endPct":${jsonNum(s.endPct)},""")
            append(""""chargeType":"${jsonEscape(s.chargeType)}",""")
            append(""""avgCurrentMa":${jsonNum(s.avgCurrentMa)},""")
            append(""""peakCurrentMa":${jsonNum(s.peakCurrentMa)},""")
            append(""""avgPowerW":${jsonNum(s.avgPowerW)},""")
            append(""""peakPowerW":${jsonNum(s.peakPowerW)},""")
            append(""""maxTempC":${jsonNum(s.maxTempC)},""")
            append(""""energyAddedMah":${jsonNum(s.energyAddedMah)},""")
            append(""""energyAddedWh":${jsonNum(s.energyAddedWh)},""")
            append(""""startChargeCounterMah":${jsonNum(s.startChargeCounterMah)},""")
            append(""""endChargeCounterMah":${jsonNum(s.endChargeCounterMah)}""")
            appendLine(if (index == sessions.lastIndex) "}" else "},")
        }
        appendLine("  ],")

        appendLine("""  "samples": [""")
        samples.forEachIndexed { index, s ->
            append("    {")
            append(""""id":${s.id},""")
            append(""""sessionId":${jsonNum(s.sessionId)},""")
            append(""""ts":${s.ts},""")
            append(""""levelPct":${s.levelPct},""")
            append(""""currentMa":${jsonNum(s.currentMa)},""")
            append(""""voltageMv":${jsonNum(s.voltageMv)},""")
            append(""""tempC":${jsonNum(s.tempC)},""")
            append(""""powerW":${jsonNum(s.powerW)},""")
            append(""""screenOn":${s.screenOn}""")
            appendLine(if (index == samples.lastIndex) "}" else "},")
        }
        appendLine("  ],")

        appendLine("""  "healthEstimates": [""")
        health.forEachIndexed { index, h ->
            append("    {")
            append(""""id":${h.id},""")
            append(""""ts":${h.ts},""")
            append(""""measuredCapacityMah":${jsonNum(h.measuredCapacityMah)},""")
            append(""""designCapacityMah":${jsonNum(h.designCapacityMah)},""")
            append(""""healthPct":${jsonNum(h.healthPct)},""")
            append(""""sourceSessionId":${jsonNum(h.sourceSessionId)}""")
            appendLine(if (index == health.lastIndex) "}" else "},")
        }
        appendLine("  ],")

        appendLine("""  "dailySummaries": [""")
        daily.forEachIndexed { index, d ->
            append("    {")
            append(""""date":"${jsonEscape(d.date)}",""")
            append(""""screenOnDrainPctPerHr":${jsonNum(d.screenOnDrainPctPerHr)},""")
            append(""""screenOffDrainPctPerHr":${jsonNum(d.screenOffDrainPctPerHr)},""")
            append(""""cycles":${jsonNum(d.cycles)},""")
            append(""""avgTempC":${jsonNum(d.avgTempC)},""")
            append(""""maxTempC":${jsonNum(d.maxTempC)},""")
            append(""""chargeSessions":${d.chargeSessions},""")
            append(""""energyAddedMah":${jsonNum(d.energyAddedMah)}""")
            appendLine(if (index == daily.lastIndex) "}" else "},")
        }
        appendLine("  ]")
        append("}")
    }

    // --- Primitives ---

    /** Locale-independent float rendering; empty string for null so the CSV column stays aligned. */
    private fun num(value: Float?): String =
        value?.let { String.format(Locale.US, "%.3f", it) } ?: ""

    private fun jsonNum(value: Float?): String =
        value?.let { String.format(Locale.US, "%.3f", it) } ?: "null"

    private fun jsonNum(value: Int?): String = value?.toString() ?: "null"

    private fun jsonNum(value: Long?): String = value?.toString() ?: "null"

    /** Quotes and escapes a CSV field only when it actually needs it. */
    private fun csvField(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }

    private fun jsonEscape(value: String): String = buildString {
        value.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                // Control characters must be escaped as \u to stay valid JSON.
                else -> if (c < ' ') append(String.format(Locale.US, "\\u%04x", c.code)) else append(c)
            }
        }
    }

    /** UTC ISO-8601, so exports from different devices and timezones are directly comparable. */
    private fun isoUtc(millis: Long): String = ISO_FORMAT.get()!!.format(Date(millis))

    private companion object {
        const val EXPORT_DIR = "exports"
        const val FILE_STAMP_PATTERN = "yyyyMMdd-HHmmss"

        /**
         * SimpleDateFormat is not thread-safe, and exports run on the IO dispatcher, so the
         * formatter is thread-confined rather than shared.
         */
        val ISO_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue() =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
        }
    }
}
