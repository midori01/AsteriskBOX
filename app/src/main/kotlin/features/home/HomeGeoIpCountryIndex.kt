// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.home

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import app.R
import engine.network.withProxyAuthenticator
import engine.singbox.runtime.SingBoxConnection
import features.monitoring.network.PublicProbeProxy
import features.monitoring.network.countryCodeToEmoji
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.GZIPInputStream

internal data class HomeProxyCountryFlow(
    val countryCode: String,
    val connectionCount: Int,
    val weight: Float,
    val city: String? = null,
    val latitude: Float? = null,
    val longitude: Float? = null,
    val outboundDominant: Boolean = false,
)

internal data class HomeCityGeoEntry(
    val countryCode: String,
    val city: String?,
    val latitude: Float?,
    val longitude: Float?,
    val fetchedAtMillis: Long,
)

/**
 * Compact offline IPv4-to-ISO2 lookup backed by [R.raw.geoip_country].
 * Boundary keys are stored shifted by [Int.MIN_VALUE] so standard signed
 * [IntArray.binarySearch] preserves unsigned IPv4 ordering with zero boxing.
 */
internal class HomeGeoIpCountryTable(
    private val isoTable: Array<String>,
    private val shiftedStarts: IntArray,
    private val countryIndices: ByteArray,
) {
    fun lookupIpv4(rawHost: String): String? {
        val ipv4 = parsePublicIpv4OrNull(rawHost) ?: return null
        val key = ipv4 xor Int.MIN_VALUE
        val rawIdx = shiftedStarts.binarySearch(key)
        val idx = if (rawIdx >= 0) rawIdx else (-rawIdx - 2)
        if (idx !in countryIndices.indices) return null
        val code = countryIndices[idx].toInt() and 0xFF
        if (code == 0 || code > isoTable.size) return null
        return isoTable[code - 1]
    }

    fun lookupConnectionDestination(destinationIp: String, destinationAddress: String): String? {
        if (destinationIp.isNotEmpty()) {
            lookupIpv4(destinationIp)?.let { return it }
        }
        val fallbackHost = extractHostPart(destinationAddress)
        if (fallbackHost.isNotEmpty() && fallbackHost != destinationIp) {
            lookupIpv4(fallbackHost)?.let { return it }
        }
        return lookupCcTld(fallbackHost)
    }
}

internal object HomeGeoIpCountryIndex {
    @Volatile
    private var cached: HomeGeoIpCountryTable? = null

    fun peekCached(): HomeGeoIpCountryTable? = cached

    suspend fun load(context: Context): HomeGeoIpCountryTable {
        cached?.let { return it }
        val appContext = context.applicationContext
        val loaded = withContext(Dispatchers.IO) {
            cached?.let { return@withContext it }
            DataInputStream(
                BufferedInputStream(
                    GZIPInputStream(appContext.resources.openRawResource(R.raw.geoip_country)),
                    16 * 1024,
                ),
            ).use { input ->
                val isoCount = input.readUnsignedShort()
                val isoBytes = ByteArray(2)
                val isoTable = Array(isoCount) {
                    input.readFully(isoBytes)
                    String(isoBytes, Charsets.US_ASCII)
                }
                val entryCount = input.readInt()
                val shiftedStarts = IntArray(entryCount)
                var current = 0L
                for (i in 0 until entryCount) {
                    var delta = 0L
                    var shift = 0
                    while (true) {
                        val b = input.readUnsignedByte()
                        delta = delta or ((b and 0x7F).toLong() shl shift)
                        if ((b and 0x80) == 0) break
                        shift += 7
                    }
                    current += delta
                    shiftedStarts[i] = current.toInt() xor Int.MIN_VALUE
                }
                val countryIndices = ByteArray(entryCount)
                input.readFully(countryIndices)
                HomeGeoIpCountryTable(isoTable, shiftedStarts, countryIndices)
            }
        }
        cached = loaded
        return loaded
    }
}

/**
 * Lightweight in-memory LRU cache resolving active /24 IPv4 prefixes to city-level
 * coordinates via geojs.io batch endpoint (routed through the active sing-box local proxy).
 * Domain-only destinations are keyed by host and resolved remotely by ip-api, so no local DNS
 * query is made for those hosts.
 */
internal object HomeFlowCityGeoCache {
    private const val MaxEntries = 256
    private const val CacheTtlMillis = 7L * 24L * 60L * 60L * 1_000L
    private const val FailureCooldownMillis = 3L * 60L * 1_000L
    private const val BatchTimeoutMillis = 8_000
    private const val CacheFileName = "home_flow_city_cache"

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, HomeCityGeoEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HomeCityGeoEntry>?): Boolean =
            size > MaxEntries
    }
    private val failedAt = HashMap<String, Long>(32)
    private val json = Json { ignoreUnknownKeys = true }
    private var loaded = false

    fun load(context: Context) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
        }
        val file = File(context.applicationContext.filesDir, CacheFileName)
        val text = runCatching { AtomicFile(file).readFully().toString(Charsets.UTF_8) }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            for (line in text.lineSequence()) {
                if (line.isBlank()) continue
                val fields = line.split('\t')
                if (fields.size != 6) continue
                val prefix = fields[0]
                val fetchedAtMillis = fields[1].toLongOrNull() ?: continue
                val countryCode = fields[2]
                if (prefix.isEmpty() || countryCode.length != 2) continue
                if (now - fetchedAtMillis > CacheTtlMillis) continue
                cache.putIfAbsent(prefix, HomeCityGeoEntry(
                    countryCode = countryCode,
                    city = fields[5].takeIf { it.isNotEmpty() },
                    latitude = fields[3].toFloatOrNull(),
                    longitude = fields[4].toFloatOrNull(),
                    fetchedAtMillis = fetchedAtMillis,
                ))
            }
        }
    }

    fun peek(prefix24: String): HomeCityGeoEntry? {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val entry = cache[prefix24] ?: return null
            if (now - entry.fetchedAtMillis > CacheTtlMillis) {
                cache.remove(prefix24)
                return null
            }
            return entry
        }
    }

    fun shouldQuery(prefix24: String): Boolean {
        val nowMillis = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val existing = cache[prefix24]
            if (existing != null && nowMillis - existing.fetchedAtMillis <= CacheTtlMillis) return false
            val failed = failedAt[prefix24]
            if (failed != null && nowElapsed - failed <= FailureCooldownMillis) return false
            return true
        }
    }

    suspend fun fetchBatch(
        prefixToSampleIp: Map<String, String>,
        proxy: PublicProbeProxy?,
        context: Context,
    ): Boolean {
        if (prefixToSampleIp.isEmpty()) return false
        val nowMillis = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val ipToPrefix = HashMap<String, String>(prefixToSampleIp.size * 2)
        val ips = ArrayList<String>(prefixToSampleIp.size)
        val hosts = ArrayList<String>(prefixToSampleIp.size)
        for ((prefix, ip) in prefixToSampleIp) {
            if (!shouldQuery(prefix)) continue
            ipToPrefix[ip] = prefix
            if (parsePublicIpv4OrNull(ip) != null) ips += ip else hosts += ip
        }
        if (ipToPrefix.isEmpty()) return false

        val geoJsQuery = URLEncoder.encode(ips.joinToString(","), "UTF-8")
        return withContext(Dispatchers.IO) {
            load(context)
            val geoJsArray = if (ips.isNotEmpty()) {
                requestJsonArray(
                    url = "https://get.geojs.io/v1/ip/geo.json?ip=$geoJsQuery",
                    postBody = null,
                    proxy = proxy,
                )
            } else {
                null
            }
            val geoJsEntries = HashMap<String, HomeCityGeoEntry>(ips.size * 2)
            val geoJsCityIps = HashSet<String>(ips.size * 2)
            if (geoJsArray != null) {
                for (element in geoJsArray) {
                    val obj = element as? JsonObject ?: continue
                    val ip = obj["ip"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (ip !in ipToPrefix) continue
                    val iso = obj["country_code"]?.jsonPrimitive?.contentOrNull
                        ?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 } ?: continue
                    val lat = obj["latitude"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toFloat()
                        ?.takeIf { it in -90f..90f }
                    val lon = obj["longitude"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toFloat()
                        ?.takeIf { it in -180f..180f }
                    val city = obj["city"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    if (city != null) geoJsCityIps += ip
                    geoJsEntries[ip] = HomeCityGeoEntry(
                        countryCode = iso,
                        city = city
                            ?: obj["region"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                        latitude = lat,
                        longitude = lon,
                        fetchedAtMillis = nowMillis,
                    )
                }
            }

            val ipApiIps = if (geoJsArray == null) ips else ips.filter { it !in geoJsCityIps }
            val ipApiEntries = HashMap<String, HomeCityGeoEntry>(ipApiIps.size * 2)
            if (ipApiIps.isNotEmpty() && proxy != null) {
                val payload = buildJsonArray {
                    for (ip in ipApiIps) add(JsonPrimitive(ip))
                }.toString()
                val ipApiArray = requestJsonArray(
                    url = "http://ip-api.com/batch?fields=status,countryCode,city,lat,lon,query",
                    postBody = payload,
                    proxy = proxy,
                )
                if (ipApiArray != null) {
                    for (element in ipApiArray) {
                        val obj = element as? JsonObject ?: continue
                        val ip = obj["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (ip !in ipToPrefix) continue
                        ipApiEntry(obj, nowMillis)?.let { ipApiEntries[ip] = it }
                    }
                }
            }
            // The batch endpoint only takes IPs; the single endpoint resolves a host on ip-api's side.
            if (proxy != null) {
                for (host in hosts) {
                    val obj = requestJsonArray(
                        url = "http://ip-api.com/json/${URLEncoder.encode(host, "UTF-8")}" +
                            "?fields=status,countryCode,city,lat,lon",
                        postBody = null,
                        proxy = proxy,
                    )?.firstOrNull() as? JsonObject ?: continue
                    ipApiEntry(obj, nowMillis)?.let { ipApiEntries[host] = it }
                }
            }

            var updated = false
            synchronized(lock) {
                for (ip in ipToPrefix.keys) {
                    val prefix = ipToPrefix[ip] ?: continue
                    val entry = ipApiEntries[ip]?.takeIf { it.city != null } ?: geoJsEntries[ip] ?: ipApiEntries[ip]
                    if (entry != null) {
                        cache[prefix] = entry
                        failedAt.remove(prefix)
                        updated = true
                    } else {
                        failedAt[prefix] = nowElapsed
                    }
                }
            }
            if (updated) save(context)
            updated
        }
    }

    private fun ipApiEntry(obj: JsonObject, fetchedAtMillis: Long): HomeCityGeoEntry? {
        if (obj["status"]?.jsonPrimitive?.contentOrNull != "success") return null
        val iso = obj["countryCode"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 } ?: return null
        return HomeCityGeoEntry(
            countryCode = iso,
            city = obj["city"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
            latitude = obj["lat"]?.jsonPrimitive?.doubleOrNull?.toFloat()?.takeIf { it in -90f..90f },
            longitude = obj["lon"]?.jsonPrimitive?.doubleOrNull?.toFloat()?.takeIf { it in -180f..180f },
            fetchedAtMillis = fetchedAtMillis,
        )
    }

    private fun save(context: Context) {
        val lines = synchronized(lock) {
            cache.entries.map { (prefix, entry) ->
                listOf(
                    prefix,
                    entry.fetchedAtMillis.toString(),
                    entry.countryCode,
                    entry.latitude?.toString().orEmpty(),
                    entry.longitude?.toString().orEmpty(),
                    entry.city.orEmpty(),
                ).joinToString("\t")
            }
        }
        val _ = runCatching {
            val atomic = AtomicFile(File(context.applicationContext.filesDir, CacheFileName))
            val output = atomic.startWrite()
            try {
                output.write(lines.joinToString("\n").toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (error: Throwable) {
                atomic.failWrite(output)
                throw error
            }
        }
    }

    private fun requestJsonArray(
        url: String,
        postBody: String?,
        proxy: PublicProbeProxy?,
    ): JsonArray? {
        val body = runCatching {
            proxy.withProxyAuthenticator {
                val raw = if (proxy != null) {
                    URI(url).toURL().openConnection(proxy.proxy)
                } else {
                    URI(url).toURL().openConnection()
                }
                val conn = (raw as HttpURLConnection).apply {
                    requestMethod = if (postBody != null) "POST" else "GET"
                    connectTimeout = BatchTimeoutMillis
                    readTimeout = BatchTimeoutMillis
                    useCaches = false
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "AsteriskBOX")
                    proxy?.proxyAuthorization?.let { setRequestProperty("Proxy-Authorization", it) }
                    if (postBody != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    }
                }
                try {
                    if (postBody != null) {
                        conn.outputStream.use { it.write(postBody.toByteArray(Charsets.UTF_8)) }
                    }
                    if (conn.responseCode !in 200..299) return@withProxyAuthenticator null
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    conn.disconnect()
                }
            }
        }.getOrNull() ?: return null
        return runCatching {
            when (val element = json.parseToJsonElement(body)) {
                is JsonArray -> element
                is JsonObject -> JsonArray(listOf(element))
                else -> null
            }
        }.getOrNull()
    }
}

internal data class ConnectionGeo(val countryCode: String, val city: String?) {
    fun label(): String {
        val place = city?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it, $countryCode" } ?: countryCode
        return "$place ${countryCodeToEmoji(countryCode)}"
    }
}

internal fun SingBoxConnection.destinationGeo(): ConnectionGeo? {
    val geoKey = publicIpv4Prefix24OrNull(destinationIp)
        ?: flowGeoHostKeyOrNull(destinationIp, destinationAddress)
    geoKey?.let(HomeFlowCityGeoCache::peek)?.let { return ConnectionGeo(it.countryCode, it.city) }
    return HomeGeoIpCountryIndex.peekCached()
        ?.lookupConnectionDestination(destinationIp, destinationAddress)
        ?.let { ConnectionGeo(it, city = null) }
}

internal fun publicIpv4Prefix24OrNull(rawHost: String): String? {
    val ip = parsePublicIpv4OrNull(rawHost) ?: return null
    val b0 = (ip ushr 24) and 0xFF
    val b1 = (ip ushr 16) and 0xFF
    val b2 = (ip ushr 8) and 0xFF
    return "$b0.$b1.$b2"
}

/**
 * Host name of a destination without a usable public IPv4, e.g. a request through the local
 * mixed proxy that is resolved remotely, or a FakeIP answer.
 */
internal fun flowGeoHostKeyOrNull(destinationIp: String, destinationAddress: String): String? {
    val host = extractHostPart(destinationAddress).ifEmpty { destinationIp }.lowercase(Locale.ROOT)
    if (host.length !in 4..253 || '.' !in host || host.none { it in 'a'..'z' }) return null
    if (host.any { it !in 'a'..'z' && it !in '0'..'9' && it != '.' && it != '-' }) return null
    return host
}

internal fun extractHostPart(endpoint: String): String {
    val trimmed = endpoint.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("[")) {
        val close = trimmed.indexOf(']')
        return if (close > 1) trimmed.substring(1, close) else trimmed
    }
    val firstColon = trimmed.indexOf(':')
    val lastColon = trimmed.lastIndexOf(':')
    return if (firstColon > 0 && firstColon == lastColon) {
        trimmed.substring(0, firstColon)
    } else {
        trimmed
    }
}

private fun parsePublicIpv4OrNull(host: String): Int? {
    val len = host.length
    if (len < 7 || len > 15) return null
    var octet = 0
    var octetDigits = 0
    var dots = 0
    var acc = 0
    for (i in 0 until len) {
        val ch = host[i]
        if (ch == '.') {
            if (octetDigits == 0 || dots >= 3) return null
            acc = (acc shl 8) or octet
            octet = 0
            octetDigits = 0
            dots += 1
        } else if (ch in '0'..'9') {
            octet = octet * 10 + (ch - '0')
            if (octet > 255) return null
            octetDigits += 1
        } else {
            return null
        }
    }
    if (dots != 3 || octetDigits == 0) return null
    val ip = (acc shl 8) or octet
    val b0 = (ip ushr 24) and 0xFF
    val b1 = (ip ushr 16) and 0xFF
    // Filter RFC1918, loopback, link-local, CGNAT, FakeIP (198.18/15), multicast & reserved.
    if (
        b0 == 0 ||
        b0 == 10 ||
        b0 == 127 ||
        (b0 == 100 && b1 in 64..127) ||
        (b0 == 169 && b1 == 254) ||
        (b0 == 172 && b1 in 16..31) ||
        (b0 == 192 && b1 == 168) ||
        (b0 == 198 && (b1 == 18 || b1 == 19)) ||
        b0 >= 224
    ) {
        return null
    }
    return ip
}

private val WellKnownCcTldToIso = mapOf(
    "jp" to "JP",
    "sg" to "SG",
    "hk" to "HK",
    "tw" to "TW",
    "kr" to "KR",
    "de" to "DE",
    "uk" to "GB",
    "fr" to "FR",
    "au" to "AU",
    "nl" to "NL",
    "ca" to "CA",
    "ru" to "RU",
    "in" to "IN",
    "br" to "BR",
    "ch" to "CH",
    "se" to "SE",
    "cn" to "CN",
)

private fun lookupCcTld(host: String): String? {
    val dot = host.lastIndexOf('.')
    if (dot < 1 || dot >= host.length - 1) return null
    val tld = host.substring(dot + 1).lowercase(Locale.ROOT)
    return WellKnownCcTldToIso[tld]
}
