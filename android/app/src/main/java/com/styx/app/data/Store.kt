package com.styx.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.styx.app.core.JArr
import com.styx.app.core.JObj
import com.styx.app.core.jarr
import com.styx.app.core.jobj
import com.styx.app.core.parseJsonObj
import com.styx.app.core.WorkerUsage
import com.styx.app.core.render
import com.styx.app.model.AppSettings
import com.styx.app.model.Deployment
import com.styx.app.model.LastGood
import com.styx.app.model.Method
import com.styx.app.model.ScanKind
import com.styx.app.model.ScanResult
import com.styx.app.model.Upstream
import com.styx.app.model.UpstreamType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore(name = "styx")

/** AES-256-GCM with an Android Keystore key; used for the CF token and proxy passwords. */
object SecretBox {
    private const val ALIAS = "styx-secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String {
        if (stored.isEmpty() || !stored.contains(":")) return ""
        return try {
            val (ivB64, ctB64) = stored.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)),
            )
            String(cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
    }
}

class Store(private val context: Context) {
    private object K {
        val settings = stringPreferencesKey("settings")
        val method = stringPreferencesKey("method")
        val deployments = stringPreferencesKey("deployments")
        val upstreams = stringPreferencesKey("upstreams")
        val selDeployment = stringPreferencesKey("sel_deployment")
        val selUpstream = stringPreferencesKey("sel_upstream")
        val lastGood = stringPreferencesKey("last_good")
        val scanResults = stringPreferencesKey("scan_results")
        val cfToken = stringPreferencesKey("cf_token_enc")
        val usageCache = stringPreferencesKey("usage_cache")
    }

    private fun <T> flow(key: androidx.datastore.preferences.core.Preferences.Key<String>, parse: (String?) -> T): Flow<T> =
        context.dataStore.data.map { parse(it[key]) }

    private suspend fun put(key: androidx.datastore.preferences.core.Preferences.Key<String>, value: String) {
        context.dataStore.edit { it[key] = value }
    }

    // ---- settings
    val settings: Flow<AppSettings> = flow(K.settings) { s ->
        if (s.isNullOrEmpty()) AppSettings() else try {
            val o = parseJsonObj(s)
            AppSettings(
                themeMode = o.str("themeMode", "system"),
                dynamicColor = o.bool("dynamicColor", true),
                amoled = o.bool("amoled"),
                fragment = o.bool("fragment"),
                masqueHttp2 = o.bool("masqueHttp2"),
                psiphonRegion = o.str("psiphonRegion"),
                scanCount = o.num("scanCount", 60).toInt().coerceIn(10, 300),
                scanConcurrency = o.num("scanConcurrency", 16).toInt().coerceIn(1, 64),
                autoConnect = o.bool("autoConnect"),
                scanMode = o.str("scanMode", "quick"),
                scanTimeoutMs = o.num("scanTimeoutMs", 4000).toInt().coerceIn(500, 15000),
                scanPorts = o.str("scanPorts", "443"),
                scanRanges = o.str("scanRanges"),
                testList = o.str("testList"),
                customSnis = o.str("customSnis"),
                masqueTactic = o.str("masqueTactic"),
                masqueNetworkKey = o.str("masqueNetworkKey"),
            )
        } catch (e: Exception) { AppSettings() }
    }

    suspend fun saveSettings(s: AppSettings) = put(K.settings, jobj(
        "themeMode" to s.themeMode, "dynamicColor" to s.dynamicColor, "amoled" to s.amoled,
        "fragment" to s.fragment, "masqueHttp2" to s.masqueHttp2, "psiphonRegion" to s.psiphonRegion,
        "scanCount" to s.scanCount, "scanConcurrency" to s.scanConcurrency, "autoConnect" to s.autoConnect,
        "scanMode" to s.scanMode, "scanTimeoutMs" to s.scanTimeoutMs, "scanPorts" to s.scanPorts,
        "scanRanges" to s.scanRanges, "testList" to s.testList, "customSnis" to s.customSnis,
        "masqueTactic" to s.masqueTactic, "masqueNetworkKey" to s.masqueNetworkKey,
    ).render())

    // ---- method
    val method: Flow<Method> = flow(K.method) { Method.fromId(it) }
    suspend fun saveMethod(m: Method) = put(K.method, m.id)

    // ---- deployments
    val deployments: Flow<List<Deployment>> = flow(K.deployments) { s ->
        if (s.isNullOrEmpty()) emptyList() else try {
            parseJsonObj(s).arr("items").mapNotNull { v ->
                val o = v as? JObj ?: return@mapNotNull null
                Deployment(
                    id = o.str("id"), name = o.str("name"), host = o.str("host"),
                    uuid = o.str("uuid"), path = o.str("path", "/"),
                    accountId = o.str("accountId"), scriptName = o.str("scriptName"),
                    createdAt = o.num("createdAt"),
                )
            }
        } catch (e: Exception) { emptyList() }
    }

    suspend fun saveDeployments(list: List<Deployment>) = put(K.deployments, jobj(
        "items" to JArr(list.map { d ->
            jobj(
                "id" to d.id, "name" to d.name, "host" to d.host, "uuid" to d.uuid,
                "path" to d.path, "accountId" to d.accountId, "scriptName" to d.scriptName,
                "createdAt" to d.createdAt,
            )
        }.toMutableList()),
    ).render())

    // ---- upstreams (passwords encrypted at rest)
    val upstreams: Flow<List<Upstream>> = flow(K.upstreams) { s ->
        if (s.isNullOrEmpty()) emptyList() else try {
            parseJsonObj(s).arr("items").mapNotNull { v ->
                val o = v as? JObj ?: return@mapNotNull null
                Upstream(
                    id = o.str("id"), name = o.str("name"),
                    type = try { UpstreamType.valueOf(o.str("type", "SOCKS5")) } catch (e: Exception) { UpstreamType.SOCKS5 },
                    host = o.str("host"), port = o.num("port").toInt(),
                    user = o.str("user"), pass = SecretBox.decrypt(o.str("passEnc")),
                    uuid = o.str("uuid"), path = o.str("path", "/"),
                    sni = o.str("sni"), tls = o.bool("tls", true),
                )
            }
        } catch (e: Exception) { emptyList() }
    }

    suspend fun saveUpstreams(list: List<Upstream>) = put(K.upstreams, jobj(
        "items" to JArr(list.map { u ->
            jobj(
                "id" to u.id, "name" to u.name, "type" to u.type.name, "host" to u.host,
                "port" to u.port, "user" to u.user, "passEnc" to SecretBox.encrypt(u.pass),
                "uuid" to u.uuid, "path" to u.path, "sni" to u.sni, "tls" to u.tls,
            )
        }.toMutableList()),
    ).render())

    // ---- selections
    val selectedDeploymentId: Flow<String> = flow(K.selDeployment) { it ?: "" }
    suspend fun saveSelectedDeploymentId(id: String) = put(K.selDeployment, id)
    val selectedUpstreamId: Flow<String> = flow(K.selUpstream) { it ?: "" }
    suspend fun saveSelectedUpstreamId(id: String) = put(K.selUpstream, id)

    // ---- last good per method
    val lastGood: Flow<Map<Method, LastGood>> = flow(K.lastGood) { s ->
        if (s.isNullOrEmpty()) emptyMap() else try {
            parseJsonObj(s).arr("items").mapNotNull { v ->
                val o = v as? JObj ?: return@mapNotNull null
                val m = Method.fromId(o.str("method"))
                m to LastGood(
                    method = m, cleanIp = o.str("cleanIp"), warpEndpoint = o.str("warpEndpoint"),
                    masqueSni = o.str("masqueSni"), deploymentId = o.str("deploymentId"),
                    upstreamId = o.str("upstreamId"), at = o.num("at"),
                )
            }.toMap()
        } catch (e: Exception) { emptyMap() }
    }

    suspend fun saveLastGood(lg: LastGood) {
        val current = lastGood.first().toMutableMap()
        current[lg.method] = lg
        put(K.lastGood, jobj(
            "items" to JArr(current.values.map { v ->
                jobj(
                    "method" to v.method.id, "cleanIp" to v.cleanIp, "warpEndpoint" to v.warpEndpoint,
                    "masqueSni" to v.masqueSni, "deploymentId" to v.deploymentId,
                    "upstreamId" to v.upstreamId, "at" to v.at,
                )
            }.toMutableList()),
        ).render())
    }

    // ---- scan results
    val scanResults: Flow<Map<ScanKind, List<ScanResult>>> = flow(K.scanResults) { s ->
        if (s.isNullOrEmpty()) emptyMap() else try {
            val root = parseJsonObj(s)
            ScanKind.entries.associateWith { kind ->
                root.arr(kind.name).mapNotNull { v ->
                    val o = v as? JObj ?: return@mapNotNull null
                    ScanResult(kind, o.str("value"), o.num("ms", -1), o.str("detail"), o.num("at"),
                        colo = o.str("colo"), jitterMs = o.num("jitterMs", -1),
                        lossPct = o.num("lossPct", -1).toInt(), speedKbps = o.num("speedKbps", -1))
                }
            }.filterValues { it.isNotEmpty() }
        } catch (e: Exception) { emptyMap() }
    }

    suspend fun saveScanResults(kind: ScanKind, results: List<ScanResult>) {
        val current = scanResults.first().toMutableMap()
        current[kind] = results.take(100)
        writeScanResults(current)
    }

    suspend fun clearScanResults(kind: ScanKind) {
        val current = scanResults.first().toMutableMap()
        current.remove(kind)
        writeScanResults(current)
    }

    private suspend fun writeScanResults(map: Map<ScanKind, List<ScanResult>>) {
        val root = JObj()
        for ((kind, list) in map) {
            root[kind.name] = JArr(list.map { r ->
                jobj("value" to r.value, "ms" to r.ms, "detail" to r.detail, "at" to r.at,
                    "colo" to r.colo, "jitterMs" to r.jitterMs, "lossPct" to r.lossPct,
                    "speedKbps" to r.speedKbps)
            }.toMutableList())
        }
        put(K.scanResults, root.render())
    }

    // ---- Cloudflare token (encrypted)
    suspend fun cfToken(): String =
        SecretBox.decrypt(context.dataStore.data.first()[K.cfToken] ?: "")

    suspend fun saveCfToken(token: String) = put(K.cfToken, SecretBox.encrypt(token.trim()))

    // ---- worker usage cache (last fetched values per script)
    val usageCache: Flow<Map<String, WorkerUsage>> = flow(K.usageCache) { s ->
        if (s.isNullOrEmpty()) emptyMap() else try {
            parseJsonObj(s).arr("items").mapNotNull { v ->
                val o = v as? JObj ?: return@mapNotNull null
                val name = o.str("scriptName")
                if (name.isEmpty()) return@mapNotNull null
                name to WorkerUsage(
                    scriptName = name,
                    requestsToday = o.num("requestsToday"),
                    errorsToday = o.num("errorsToday"),
                    cpuP50Ms = (o.get("cpuP50Ms") as? com.styx.app.core.JNum)?.v ?: -1.0,
                    last7Days = o.arr("last7Days").map { (it as? com.styx.app.core.JNum)?.v?.toLong() ?: 0L },
                    fetchedAt = o.num("fetchedAt"),
                    permissionMissing = o.bool("permissionMissing"),
                    error = o.str("error"),
                )
            }.toMap()
        } catch (e: Exception) { emptyMap() }
    }

    suspend fun saveUsageCache(map: Map<String, WorkerUsage>) = put(K.usageCache, jobj(
        "items" to JArr(map.values.map { u ->
            jobj(
                "scriptName" to u.scriptName, "requestsToday" to u.requestsToday,
                "errorsToday" to u.errorsToday, "cpuP50Ms" to u.cpuP50Ms,
                "last7Days" to u.last7Days, "fetchedAt" to u.fetchedAt,
                "permissionMissing" to u.permissionMissing, "error" to u.error,
            )
        }.toMutableList()),
    ).render())
}
