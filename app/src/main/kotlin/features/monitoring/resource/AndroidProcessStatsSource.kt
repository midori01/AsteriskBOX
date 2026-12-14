// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.resource

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import app.AppState
import engine.root.runtime.RootSupervisorController
import engine.root.runtime.runningProcessPids
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import system.ShellExecOptions
import utils.shellQuote
import java.io.File

internal enum class ProcessStatsSourceKind {
    CoreProcess,
    BoxdProcess,
}

internal data class ProcessStatsReading(
    val snapshot: ProcessTickSnapshot,
    val source: ProcessStatsSourceKind,
    val uptimeMillis: Long?,
    val memoryBytes: Long? = null,
)

internal data class AppProcessStatsReading(
    val pids: List<Int>,
    val processKeys: List<Pair<Int, Long>>,
    val snapshot: ProcessTickSnapshot,
    val uptimeMillis: Long?,
    val memoryBytes: Long?,
    val ticksFromProcStat: Boolean,
)

internal data class ProcessStatsBundle(
    val core: ProcessStatsReading? = null,
    val boxd: ProcessStatsReading? = null,
    val boxdPid: Int? = null,
    val app: AppProcessStatsReading? = null,
)

private data class RootProcessStatsSnapshot(
    val totalCpuTicks: Long? = null,
    val core: ProcessStatsReading? = null,
    val boxd: ProcessStatsReading? = null,
    val boxdPid: Int? = null,
)

internal class AndroidProcessStatsSource(
    context: Context,
    private val rootAccess: AndroidRootShellGateway,
) {
    private val appContext = context.applicationContext
    private val rootSupervisor = RootSupervisorController(context, rootAccess)

    suspend fun read(appState: AppState): ProcessStatsBundle = withContext(Dispatchers.IO) {
        val rootSnapshot = readRootProcesses(sampleCore = appState.proxyRunning)
        ProcessStatsBundle(
            core = rootSnapshot.core,
            boxd = rootSnapshot.boxd,
            boxdPid = rootSnapshot.boxdPid,
            app = readAppProcesses(rootTotalCpuTicks = rootSnapshot.totalCpuTicks),
        )
    }

    private suspend fun readRootProcesses(sampleCore: Boolean): RootProcessStatsSnapshot {
        val pids = runCatching { rootSupervisor.runningProcessPids() }.getOrNull()
            ?: return RootProcessStatsSnapshot()
        val command = buildString {
            appendLine("IFS= read -r cpu_line < /proc/stat || exit 5")
            appendLine("printf '==CPU==\\n%s\\n' \"\$cpu_line\"")
            fun appendProc(prefix: String, pid: Int) {
                appendLine("p=${pid.toString().shellQuote()}")
                appendLine("if [ -r \"/proc/\$p/stat\" ]; then")
                appendLine("  printf '==${prefix}_STAT==\\n'")
                appendLine("  cat \"/proc/\$p/stat\" 2>/dev/null")
                appendLine("  printf '\\n'")
                appendLine("fi")
                appendLine("if [ -r \"/proc/\$p/statm\" ]; then")
                appendLine("  printf '==${prefix}_STATM==\\n'")
                appendLine("  cat \"/proc/\$p/statm\" 2>/dev/null")
                appendLine("  printf '\\n'")
                appendLine("fi")
            }
            if (sampleCore) {
                pids.corePid?.let { appendProc("CORE", it) }
            }
            appendProc("BOXD", pids.boxdPid)
        }
        val result = runCatching {
            rootAccess.exec(command, ShellExecOptions(logFailure = false))
        }.getOrNull() ?: return RootProcessStatsSnapshot(boxdPid = pids.boxdPid)
        if (result.errno != 0) return RootProcessStatsSnapshot(boxdPid = pids.boxdPid)

        val sections = parseSections(result.stdout)
        val totalTicks = sections["CPU"]?.let(::parseTotalCpuTicks)
            ?: return RootProcessStatsSnapshot(boxdPid = pids.boxdPid)
        val pageSizeBytes = pageSizeBytes()
        val core = if (sampleCore) {
            sections["CORE_STAT"]?.let { stat ->
                buildReading(
                    totalTicks = totalTicks,
                    processStat = stat,
                    processStatm = sections["CORE_STATM"],
                    pageSizeBytes = pageSizeBytes,
                    source = ProcessStatsSourceKind.CoreProcess,
                )
            }
        } else {
            null
        }
        val boxd = sections["BOXD_STAT"]?.let { stat ->
            buildReading(
                totalTicks = totalTicks,
                processStat = stat,
                processStatm = sections["BOXD_STATM"],
                pageSizeBytes = pageSizeBytes,
                source = ProcessStatsSourceKind.BoxdProcess,
            )
        }
        return RootProcessStatsSnapshot(
            totalCpuTicks = totalTicks,
            core = core,
            boxd = boxd,
            boxdPid = pids.boxdPid,
        )
    }

    private fun readAppProcesses(rootTotalCpuTicks: Long?): AppProcessStatsReading? {
        val activityManager = appContext.getSystemService(ActivityManager::class.java)
        val myUid = Process.myUid()
        val pids = activityManager?.runningAppProcesses
            .orEmpty()
            .filter { it.uid == myUid }
            .map { it.pid }
            .distinct()
            .sorted()
            .ifEmpty { listOf(Process.myPid()) }

        val pageSizeBytes = pageSizeBytes() ?: return null
        val stats = mutableListOf<ProcessStat>()
        var totalRssBytes = 0L

        val myPid = Process.myPid()
        for (pid in pids) {
            val statText = readProcFile("/proc/$pid/stat") ?: if (pid != myPid && !File("/proc/$pid").exists()) {
                continue
            } else {
                return null
            }
            val stat = parseProcessStat(statText) ?: return null
            val statmText = readProcFile("/proc/$pid/statm") ?: if (pid != myPid && !File("/proc/$pid").exists()) {
                continue
            } else {
                return null
            }
            val rss = parseProcessResidentMemoryBytes(statmText, pageSizeBytes) ?: return null
            if (Long.MAX_VALUE - totalRssBytes < rss) return null
            stats += stat
            totalRssBytes += rss
        }
        if (stats.isEmpty()) return null

        val processorCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val clockTicksPerSecond = clockTicksPerSecond()
        val directTotalCpuTicks = rootTotalCpuTicks ?: readProcFile("/proc/stat")?.let(::parseTotalCpuTicks)
        val ticksFromProcStat = directTotalCpuTicks != null
        val totalCpuTicks = directTotalCpuTicks ?: run {
            val tps = clockTicksPerSecond ?: return null
            runCatching {
                Math.multiplyExact(
                    Math.multiplyExact(SystemClock.elapsedRealtime(), processorCount.toLong()),
                    tps,
                ) / 1_000L
            }.getOrNull() ?: return null
        }

        val totalProcessTicks = stats.fold(0L) { acc, item ->
            if (Long.MAX_VALUE - acc < item.processTicks) return null
            acc + item.processTicks
        }
        val orderedKeys = stats.map { it.pid to it.startTimeTicks }
            .sortedWith(compareBy({ it.first }, { it.second }))
        val primaryKey = orderedKeys.first()
        val uptimeMillis = if (stats.size == 1 && clockTicksPerSecond != null) {
            processUptimeMillis(primaryKey.second, clockTicksPerSecond)
        } else {
            null
        }
        return AppProcessStatsReading(
            pids = orderedKeys.map { it.first },
            processKeys = orderedKeys,
            snapshot = ProcessTickSnapshot(
                pid = primaryKey.first,
                processTicks = totalProcessTicks,
                totalCpuTicks = totalCpuTicks,
                processorCount = processorCount,
                startTimeTicks = primaryKey.second,
                ticksPerSecond = clockTicksPerSecond ?: 0L,
            ),
            uptimeMillis = uptimeMillis,
            memoryBytes = totalRssBytes,
            ticksFromProcStat = ticksFromProcStat,
        )
    }

    private fun parseSections(stdout: String): Map<String, String> {
        val sections = HashMap<String, StringBuilder>(5)
        var currentKey: String? = null
        for (line in stdout.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("==") && trimmed.endsWith("==") && trimmed.length > 4) {
                currentKey = trimmed.substring(2, trimmed.length - 2)
            } else if (trimmed.isNotEmpty() && currentKey != null) {
                val builder = sections.getOrPut(currentKey) { StringBuilder() }
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(line)
            }
        }
        return sections.mapValues { it.value.toString() }
    }

    private fun readProcFile(path: String): String? = runCatching {
        File(path).readText()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun clockTicksPerSecond(): Long? = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }
        .getOrNull()
        ?.takeIf { ticks -> ticks > 0L }

    private fun pageSizeBytes(): Long? = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }
        .getOrNull()
        ?.takeIf { size -> size > 0L }

    private fun buildReading(
        totalTicks: Long,
        processStat: String,
        processStatm: String?,
        pageSizeBytes: Long?,
        source: ProcessStatsSourceKind,
    ): ProcessStatsReading? {
        val process = parseProcessStat(processStat) ?: return null
        val processorCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val clockTicksPerSecond = clockTicksPerSecond()
        val memoryBytes = if (processStatm != null && pageSizeBytes != null) {
            parseProcessResidentMemoryBytes(processStatm, pageSizeBytes)
        } else {
            null
        }
        val snapshot = ProcessTickSnapshot(
            pid = process.pid,
            processTicks = process.processTicks,
            totalCpuTicks = totalTicks,
            processorCount = processorCount,
            startTimeTicks = process.startTimeTicks,
            ticksPerSecond = clockTicksPerSecond ?: 0L,
        )
        return ProcessStatsReading(
            snapshot = snapshot,
            source = source,
            uptimeMillis = clockTicksPerSecond?.let { processUptimeMillis(process.startTimeTicks, it) },
            memoryBytes = memoryBytes,
        )
    }

    private fun processUptimeMillis(startTimeTicks: Long, clockTicksPerSecond: Long): Long? {
        val startMillis = runCatching {
            Math.multiplyExact(startTimeTicks, 1_000L) / clockTicksPerSecond
        }.getOrNull() ?: return null
        return (SystemClock.elapsedRealtime() - startMillis).coerceAtLeast(0L)
    }
}
