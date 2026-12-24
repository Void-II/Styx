package com.styx.app.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class WorkerUsage(
    val scriptName: String,
    val requestsToday: Long = 0,
    val errorsToday: Long = 0,
    /** Median CPU time per invocation today, ms; -1 when unavailable. */
    val cpuP50Ms: Double = -1.0,
    /** Requests per UTC day, oldest first, today last (7 entries). */
    val last7Days: List<Long> = emptyList(),
    val fetchedAt: Long = 0L,
    val permissionMissing: Boolean = false,
    val error: String = "",
) {
    companion object {
        const val FREE_DAILY_LIMIT = 100_000L
    }
    val fraction: Float get() = (requestsToday.toFloat() / FREE_DAILY_LIMIT).coerceIn(0f, 1f)
    val percent: Int get() = (requestsToday * 100 / FREE_DAILY_LIMIT).toInt()
}

/** Milliseconds until the next UTC midnight (free quota reset). */
fun msUntilUtcMidnight(nowMs: Long = System.currentTimeMillis()): Long {
    val now = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC)
    val next = now.toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC)
    return next.toInstant().toEpochMilli() - nowMs
}

object Usage {
    private const val GRAPHQL = "https://api.cloudflare.com/client/v4/graphql"
    private val iso: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
    private val dayFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)

    /**
     * Cloudflare GraphQL Analytics: workersInvocationsAdaptive grouped by date.
     * The token needs Account Analytics: Read in addition to Workers Scripts: Edit.
     */
    suspend fun fetch(token: String, accountId: String, scriptName: String): WorkerUsage =
        withContext(Dispatchers.IO) {
            val todayStart = Instant.now().atZone(ZoneOffset.UTC).toLocalDate()
                .atStartOfDay(ZoneOffset.UTC).toInstant()
            val from = todayStart.minus(6, ChronoUnit.DAYS)
            val to = todayStart.plus(1, ChronoUnit.DAYS)
            val query = """
                query {
                  viewer {
                    accounts(filter: { accountTag: "$accountId" }) {
                      workersInvocationsAdaptive(
                        limit: 10000,
                        filter: {
                          scriptName: "$scriptName",
                          datetime_geq: "${iso.format(from)}",
                          datetime_lt: "${iso.format(to)}"
                        }
                      ) {
                        sum { requests errors }
                        quantiles { cpuTimeP50 }
                        dimensions { date }
                      }
                    }
                  }
                }
            """.trimIndent()
            try {
                val conn = URL(GRAPHQL).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 20_000
                conn.readTimeout = 30_000
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer ${token.trim()}")
                conn.setRequestProperty("Content-Type", "application/json")
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(jobj("query" to query).render())
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                conn.disconnect()
                parse(body, scriptName, todayStart)
            } catch (e: Exception) {
                WorkerUsage(scriptName, fetchedAt = System.currentTimeMillis(),
                    error = e.message ?: "network error")
            }
        }

    fun parse(body: String, scriptName: String, todayStart: Instant): WorkerUsage {
        val now = System.currentTimeMillis()
        val root = try {
            parseJsonObj(body)
        } catch (e: Exception) {
            return WorkerUsage(scriptName, fetchedAt = now, error = "bad response")
        }
        val errors = root.arr("errors")
        if (errors.isNotEmpty()) {
            val messages = errors.joinToString("; ") { (it as? JObj)?.str("message") ?: "" }
            val lower = messages.lowercase()
            val permission = listOf(
                "not authorized", "permission", "forbidden", "authentication",
                "analytics", "10000", "9109", "unauthorized",
            ).any { lower.contains(it) }
            return WorkerUsage(
                scriptName, fetchedAt = now,
                permissionMissing = permission,
                error = if (permission) "" else messages.take(200),
            )
        }
        val accounts = root.obj("data")?.obj("viewer")?.arr("accounts") ?: emptyList()
        val rows = (accounts.firstOrNull() as? JObj)
            ?.arr("workersInvocationsAdaptive") ?: emptyList()

        val byDay = mutableMapOf<String, Long>()
        var errorsToday = 0L
        var cpuP50 = -1.0
        val todayKey = dayFmt.format(todayStart)
        for (row in rows) {
            val o = row as? JObj ?: continue
            val date = o.obj("dimensions")?.str("date") ?: continue
            val sum = o.obj("sum")
            val requests = sum?.num("requests") ?: 0
            byDay[date] = (byDay[date] ?: 0) + requests
            if (date == todayKey) {
                errorsToday += sum?.num("errors") ?: 0
                val q = o.obj("quantiles")
                val cpu = (q?.get("cpuTimeP50") as? JNum)?.v
                if (cpu != null && cpu > cpuP50) cpuP50 = cpu
            }
        }
        val last7 = (6 downTo 0).map { back ->
            val key = dayFmt.format(todayStart.minus(back.toLong(), ChronoUnit.DAYS))
            byDay[key] ?: 0L
        }
        return WorkerUsage(
            scriptName = scriptName,
            requestsToday = byDay[todayKey] ?: 0L,
            errorsToday = errorsToday,
            cpuP50Ms = cpuP50,
            last7Days = last7,
            fetchedAt = now,
        )
    }
}
