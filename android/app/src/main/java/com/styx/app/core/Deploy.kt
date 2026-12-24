package com.styx.app.core

import com.styx.app.model.Deployment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.random.Random

data class CfAccount(val id: String, val name: String)

/**
 * Automated worker deployment via a Cloudflare API token.
 * Token needs: Account > Workers Scripts > Edit (and account read).
 * No KV, no admin password: UUID + path are baked into the script.
 */
object Deploy {
    private const val API = "https://api.cloudflare.com/client/v4"

    private data class Resp(val code: Int, val body: String)

    private fun request(
        token: String,
        method: String,
        path: String,
        jsonBody: String? = null,
        multipart: Pair<String, ByteArray>? = null,
    ): Resp {
        val conn = URL(API + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Authorization", "Bearer ${token.trim()}")
        if (multipart != null) {
            val (boundary, bytes) = multipart
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.outputStream.use { it.write(bytes) }
        } else if (jsonBody != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        conn.disconnect()
        return Resp(code, body)
    }

    private fun apiError(resp: Resp, what: String): String {
        val msg = try {
            val root = parseJsonObj(resp.body)
            root.arr("errors").joinToString("; ") { e ->
                (e as? JObj)?.let { "${it.num("code")} ${it.str("message")}" } ?: ""
            }.ifEmpty { resp.body.take(200) }
        } catch (e: Exception) {
            resp.body.take(200)
        }
        return "$what failed (HTTP ${resp.code}): $msg"
    }

    suspend fun verifyToken(token: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val resp = request(token, "GET", "/user/tokens/verify")
            if (resp.code != 200) return@withContext Result.failure(Exception(apiError(resp, "Token verify")))
            val status = parseJsonObj(resp.body).obj("result")?.str("status") ?: ""
            if (status != "active") Result.failure(Exception("Token status: $status"))
            else Result.success(status)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun listAccounts(token: String): Result<List<CfAccount>> = withContext(Dispatchers.IO) {
        try {
            val resp = request(token, "GET", "/accounts?per_page=50")
            if (resp.code != 200) return@withContext Result.failure(Exception(apiError(resp, "List accounts")))
            val accounts = parseJsonObj(resp.body).arr("result").mapNotNull { v ->
                val o = v as? JObj ?: return@mapNotNull null
                CfAccount(o.str("id"), o.str("name"))
            }
            if (accounts.isEmpty()) Result.failure(Exception("No accounts visible to this token"))
            else Result.success(accounts)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun randSuffix(n: Int): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        return (1..n).map { alphabet[Random.nextInt(alphabet.length)] }.joinToString("")
    }

    /**
     * Full deploy: workers.dev subdomain -> upload module script -> enable subdomain.
     * Returns the Deployment with host/uuid/path to connect with.
     */
    suspend fun deployWorker(token: String, account: CfAccount): Result<Deployment> =
        withContext(Dispatchers.IO) {
            try {
                // 1. workers.dev subdomain for the account
                val subResp = request(token, "GET", "/accounts/${account.id}/workers/subdomain")
                if (subResp.code != 200) {
                    return@withContext Result.failure(Exception(apiError(subResp, "Get workers.dev subdomain")))
                }
                val subdomain = parseJsonObj(subResp.body).obj("result")?.str("subdomain") ?: ""
                if (subdomain.isEmpty()) {
                    return@withContext Result.failure(
                        Exception("No workers.dev subdomain on this account. Create one in the Cloudflare dashboard (Workers & Pages) first."),
                    )
                }

                // 2. Generate identity and upload the script module
                val scriptName = "styx-" + randSuffix(6)
                val uuid = UUID.randomUUID().toString()
                val path = "/ws/" + randSuffix(16)
                val script = WorkerScript.generate(uuid, path) // obfuscated per deploy
                val metadata = jobj(
                    "main_module" to "worker.js",
                    "compatibility_date" to "2025-01-01",
                ).render()
                val boundary = "----Styx" + randSuffix(16)
                val body = buildMultipart(boundary, metadata, script)
                val putResp = request(
                    token, "PUT",
                    "/accounts/${account.id}/workers/scripts/$scriptName",
                    multipart = boundary to body,
                )
                if (putResp.code !in 200..299) {
                    return@withContext Result.failure(Exception(apiError(putResp, "Upload worker script")))
                }

                // 3. Enable the workers.dev route for this script
                val routeResp = request(
                    token, "POST",
                    "/accounts/${account.id}/workers/scripts/$scriptName/subdomain",
                    jsonBody = jobj("enabled" to true).render(),
                )
                if (routeResp.code !in 200..299) {
                    return@withContext Result.failure(Exception(apiError(routeResp, "Enable workers.dev route")))
                }

                Result.success(
                    Deployment(
                        id = "dep-" + randSuffix(8),
                        name = scriptName,
                        host = "$scriptName.$subdomain.workers.dev",
                        uuid = uuid,
                        path = path,
                        accountId = account.id,
                        scriptName = scriptName,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun buildMultipart(boundary: String, metadata: String, script: String): ByteArray {
        val sb = StringBuilder()
        sb.append("--").append(boundary).append("\r\n")
        sb.append("Content-Disposition: form-data; name=\"metadata\"\r\n")
        sb.append("Content-Type: application/json\r\n\r\n")
        sb.append(metadata).append("\r\n")
        sb.append("--").append(boundary).append("\r\n")
        sb.append("Content-Disposition: form-data; name=\"worker.js\"; filename=\"worker.js\"\r\n")
        sb.append("Content-Type: application/javascript+module\r\n\r\n")
        sb.append(script).append("\r\n")
        sb.append("--").append(boundary).append("--\r\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}
