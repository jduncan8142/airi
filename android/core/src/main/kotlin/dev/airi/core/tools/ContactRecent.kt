package dev.airi.core.tools

import dev.airi.core.AiriToolException
import dev.airi.core.data.ContactsController
import dev.airi.core.policy.ToolRisk
import io.modelcontextprotocol.kotlin.sdk.server.Server
import kotlinx.coroutines.CancellationException

private fun digits(s: String) = s.filter { it.isDigit() }

/** Strict: the last ten digits are the same. Decides who may be texted. */
private fun samePhone(a: String, b: String) = digits(a).takeLast(10).let { it.isNotEmpty() && it == digits(b).takeLast(10) }

/** Loose: also matches a local number without its area code. A false match here only means less texting. */
private fun maybeSamePhone(a: String, b: String): Boolean {
    val (short, long) = listOf(digits(a), digits(b)).sortedBy { it.length }
    return short.length >= 7 && long.endsWith(short) || samePhone(a, b)
}

/** Limited callers may only reach people the owner listed. */
internal fun ToolContext.requirePerson(numbers: List<String>) {
    val allowed = onlyPeople ?: return
    if (numbers.none { n -> allowed.any { samePhone(it, n) } }) {
        throw AiriToolException("PERSON_NOT_ALLOWED", "The owner hasn't listed this person for triggered runs")
    }
}

private class Person(val name: String?, val numbers: List<String>)

private suspend fun resolvePerson(who: String, contacts: ContactsController?): Person {
    val hits = contacts?.search(who, 10).orEmpty().filter { it.phones.isNotEmpty() }
    (hits.filter { it.name.equals(who, ignoreCase = true) }.singleOrNull() ?: hits.singleOrNull())
        ?.let { return Person(it.name, it.phones.distinct()) }
    return Person(null, listOf(resolveRecipient(who, contacts))) // a bare number, or a clear error
}

/**
 * One contact's recent texts and calls in one answer, so a run needn't read everyone's.
 * Anything airi couldn't check is listed, and never reported as "none".
 */
internal fun Server.registerContactRecent(ctx: ToolContext) {
    val b = ctx.bridge
    if (b.sms == null && b.phone == null) return
    airiTool(
        ctx, "contact_recent", "Recent contact with a person",
        "Shows texts and calls with one person in the last N minutes, and whether a call is in progress. Use it before texting " +
            "someone automatically. Read not_checked: those could hide a recent text or call, so don't assume there was none.",
        ToolRisk.READ,
        schema {
            string("who", "Contact name or phone number", req = true)
            integer("minutes", "How far back to look (default 30, max 1440)")
        },
    ) { a ->
        val who = resolvePerson(a.requireString("who"), b.contacts)
        ctx.requirePerson(who.numbers)
        val minutes = (a.int("minutes") ?: 30).coerceIn(1, 1440)
        val since = ctx.now() - minutes * 60_000L
        val notChecked = mutableListOf("chat (RCS) messages the owner sent, and MMS")

        suspend fun <T> check(label: String, block: suspend () -> T?): T? = try {
            block().also { if (it == null) notChecked += label }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notChecked += label
            null
        }

        val texts = check("SMS") {
            b.sms?.let { sms -> who.numbers.flatMap { sms.read(null, it, 100) }.distinctBy { it.id }.filter { it.dateMs >= since }.sortedBy { it.dateMs } }
        }
        val calls = check("call log") {
            b.phone?.callLog(100)?.filter { c -> c.dateMs + c.durationSec * 1000 >= since && who.numbers.any { maybeSamePhone(it, c.number) } }
        }
        val notices = check("notifications") { b.notifications?.list(includeRecent = true, includeOngoing = true) }
        val fromThem = notices?.filter { n -> n.postedMs >= since && n.category != "call" && who.name != null && n.title?.contains(who.name, true) == true }
        val onCall = when (b.inCall) {
            null -> "unknown"
            false -> "no"
            true -> {
                val titles = notices.orEmpty().filter { it.active && it.category == "call" }.mapNotNull { it.title }
                when {
                    who.name != null && titles.any { it.contains(who.name, true) } -> "yes, with this person"
                    who.numbers.any { n -> titles.any { maybeSamePhone(it, n) } } -> "yes, with this person"
                    titles.isNotEmpty() -> "yes, with someone else (${titles.joinToString()})"
                    else -> "yes, but airi can't tell with whom"
                }
            }
        }
        text(
            buildString {
                appendLine(UNTRUSTED)
                appendLine("person: ${who.name ?: "unknown name"} <${who.numbers.joinToString()}>")
                appendLine("window: last $minutes min, now ${fmtTime(ctx.now())}")
                appendLine("on_call_now: $onCall")
                append("texts:")
                appendLine(
                    texts?.joinToString("") { "\n  ${fmtTime(it.dateMs)} ${if (it.box == "inbox") "them" else "me (${it.box})"}: ${it.body.oneLine(300)}" }
                        ?.ifEmpty { " none found" } ?: " not checked",
                )
                append("calls:")
                appendLine(
                    calls?.joinToString("") { "\n  ${fmtTime(it.dateMs)} ${it.type} ${it.durationSec}s" }?.ifEmpty { " none found" } ?: " not checked",
                )
                append("notifications from them:")
                appendLine(
                    if (who.name == null) " not checked (no contact name)"
                    else fromThem?.joinToString("") { "\n  ${fmtTime(it.postedMs)} ${it.appLabel ?: it.packageName}: ${it.text.orEmpty().oneLine(300)}" }
                        ?.ifEmpty { " none found" } ?: " not checked",
                )
                append("not_checked: ${notChecked.joinToString("; ")}")
            },
        )
    }
}
