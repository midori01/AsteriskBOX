// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.network

internal class DnsLogParser {
    private val recentAnswers = LinkedHashMap<Long, DnsEvent>()
    private var sequence = 0L

    fun reset() {
        recentAnswers.clear()
    }

    fun parse(line: String): DnsEvent? {
        val tag = line.indexOf("dns: ")
        if (tag < 0) return null
        val prefix = DnsLogPrefix.matchEntire(AnsiColor.replace(line.substring(0, tag), "")) ?: return null
        val contextId = prefix.groupValues[1].toLongOrNull()
        val delay = prefix.groupValues[2].toDelayMillis()
        val message = line.substring(tag + "dns: ".length)
        val now = System.currentTimeMillis()
        val previous = contextId?.let(recentAnswers::get)?.takeIf {
            delay != null && it.delay != null && delay - it.delay in 0L..DnsAnswerGroupMillis &&
                now - it.time in 0L..DnsAnswerGroupMillis
        }
        val verb = message.substringBefore(' ')
        if (verb == "exchanged" || verb == "cached" || verb == "optimistic") {
            val parts = message.split(' ', limit = 7)
            if (parts.size != 7 || parts[1] != parts[5] || parts[3].toLongOrNull() == null) return null
            val name = parts[2].removeDnsRootDot()
            val type = parts[1].toDnsType()
            val source = if (verb == "exchanged") "upstream" else "cache"
            val answer = DnsAnswer(name, type, parts[6])
            val group = previous?.takeIf {
                it.answerSource == source && answer !in it.answers && it.answers.any { record ->
                    (record.name == name && record.type == type) ||
                        (record.type == 5 && record.data.removeDnsRootDot() == name)
                }
            }
            val event = if (group == null) {
                DnsEvent(++sequence, now, delay, name, type, "answered", answers = listOf(answer), answerSource = source)
            } else {
                if (group.answers.size == MaxAnswers) return null
                group.copy(
                    delay = delay,
                    qtype = if (group.qtype == 5) type else group.qtype,
                    answers = group.answers + answer,
                )
            }
            if (contextId != null) {
                recentAnswers.remove(contextId)
                recentAnswers[contextId] = event
                if (recentAnswers.size > MaxContexts) recentAnswers.remove(recentAnswers.keys.first())
            }
            return event
        }

        val lookup = DnsLookupSuccess.matchEntire(message)
        if (lookup != null) {
            val name = lookup.groupValues[1].removeDnsRootDot()
            val answers = lookup.groupValues[2].splitToSequence(' ').filter(String::isNotBlank).take(MaxAnswers)
                .map { address -> DnsAnswer(name, if (':' in address) 28 else 1, address) }.toList()
            val type = answers.firstOrNull()?.type?.takeIf { first -> answers.all { it.type == first } } ?: 0
            val group = previous?.takeIf { it.qname == name }
            if (contextId != null) recentAnswers.remove(contextId)
            if (group != null) {
                return group.copy(
                    delay = delay,
                    qtype = type,
                    rcode = 0,
                    answers = (group.answers + answers).distinctBy { it.type to it.data }.take(MaxAnswers),
                )
            }
            return DnsEvent(++sequence, now, delay, name, type, "answered", rcode = 0, answers = answers)
        }

        val failure = DnsFailure.matchEntire(message) ?: return null
        if (contextId != null) recentAnswers.remove(contextId)
        val name = failure.groupValues[1].removeDnsRootDot()
        val type = failure.groupValues[2].toDnsType()
        val reason = failure.groupValues[3].substringAfterLast(": ")
        val rcode = when (reason) {
            "FORMERR" -> 1
            "SERVFAIL" -> 2
            "NXDOMAIN" -> 3
            "NOTIMP" -> 4
            "REFUSED" -> 5
            else -> null
        }
        val status = when (reason) {
            "context deadline exceeded", "i/o timeout", "timeout" -> "timeout"
            else -> "failed"
        }
        val source = if (message.endsWith(" (cached)")) "cache" else null
        return DnsEvent(++sequence, now, delay, name, type, status, rcode = rcode, answerSource = source)
    }

    private fun String.toDelayMillis(): Long? = when {
        endsWith("ms") -> removeSuffix("ms").toLong()
        'm' in this -> substringBefore('m').toLong() * 60_000L + substringAfter('m').removeSuffix("s").toLong() * 1_000L
        endsWith("s") -> substringBefore('.').toLong() * 1_000L + substringAfter('.').removeSuffix("s").toLong() * 10L
        else -> null
    }
}

private fun String.removeDnsRootDot(): String = removeSuffix(".").ifEmpty { "." }

private fun String.toDnsType(): Int =
    DnsLogRecordTypes[this] ?: removePrefix("TYPE").toIntOrNull()?.takeIf { it in 1..65535 } ?: 0

private val AnsiColor = Regex("\\u001B\\[[0-9;]*m")
private val DnsLogPrefix = Regex(
    """(?:(?:[+-]\d{4} \d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2} )?(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL|PANIC)(?:\[-?\d+\])? )?(?:\[(\d{1,10}) (\d{1,12}(?:ms|\.\d{1,2}s|m\d{1,2}s))\] )?""",
)
private val DnsLookupSuccess = Regex("""lookup succeed for ([^\s:]+): (.+)""")
private val DnsFailure = Regex(
    """(?:exchange failed for|lookup failed for|lookup rejected for|response rejected for) ([^\s:]+)(?: [A-Z0-9]+ ([A-Z0-9]+))?(?:: (.*?))?(?: \(cached\))?""",
)

private val DnsLogRecordTypes = mapOf(
    "A" to 1, "NS" to 2, "CNAME" to 5, "SOA" to 6, "PTR" to 12, "MX" to 15, "TXT" to 16,
    "AAAA" to 28, "SRV" to 33, "NAPTR" to 35, "DS" to 43, "RRSIG" to 46, "DNSKEY" to 48,
    "SVCB" to 64, "HTTPS" to 65, "ANY" to 255, "CAA" to 257,
)

private const val DnsAnswerGroupMillis = 25L
private const val MaxAnswers = 32
private const val MaxContexts = 128
