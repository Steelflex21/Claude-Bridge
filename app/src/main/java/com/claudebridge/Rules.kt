package com.claudebridge

import java.util.Locale

/** Claude models the app can switch between. The key is also Claude Code's own alias. */
enum class Model(val key: String, val label: String, val blurb: String) {
    HAIKU("haiku", "Haiku", "Fastest, lightest on your plan"),
    SONNET("sonnet", "Sonnet", "Balanced, good everyday choice"),
    OPUS("opus", "Opus", "Strongest, slower, uses your plan fastest");

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(s: String) = entries.firstOrNull { s.contains(it.key, true) } ?: SONNET
    }
}

/** Short spoken commands the app answers itself, without using Claude. */
object Voice {
    private const val NAMES = "opus|opis|opus's|sonnet|sonnets|sonic|sonnett|haiku|haikus|hiku|high coup|hi coo"
    private val stopRe = Regex("^(stop|cancel|abort|never ?mind|forget it)( it| that| the task| what you'?re doing| working)?$")
    private val statusRe = Regex("^(status|update|progress|any updates?|are you done|done yet|is it done|did it work|what'?s the status|how'?s it going|what happened)( yet| with that| on that)?$")
    private val resetRe = Regex("^(new chat|new conversation|reset|start over|clear (the )?(chat|conversation))$")
    private val restartRe = Regex("^(please )?(restart|reboot|relaunch) (the |your )?(claude )?(bridge|server|bridge server)( server)?( please)?$")
    private val askModelRe = Regex("^(which|what) (claude )?model( are you| is this| am i)?( using| on| running)?( right now| now)?$")
    private val switchRe = Regex(
        "^(?:please )?(?:can you |could you )?(?:switch|change|set|go|move|swap|use)(?: over| back)?" +
            "(?: (?:the |your )?(?:claude )?model)?(?: to| using)?(?: claude| the)? ($NAMES)(?: model)?(?: please| now| from now on| instead)*$"
    )
    private val yesRe = Regex("^(yes|yeah|yep|yup|sure|ok|okay|confirm|confirmed|affirmative|go ahead|do it|send it|book it|buy it|call them)(,? (please|yes|sure|confirm|confirmed|do it|send it|book it|buy it|go ahead|that'?s (right|correct|fine|good)))*$")
    private val noRe = Regex("^(no|nope|nah|don'?t|do not|cancel|stop|never ?mind|forget it)(,? (thanks|thank you|don'?t|do not|cancel|send it|do it|do that|it|that))*$")

    fun norm(t: String) = t.lowercase(Locale.US).replace('’', '\'').replace(Regex("\\s+"), " ").trim().trim('.', '!', '?', ',', ' ')

    fun isStop(t: String) = stopRe.matches(t)
    fun isStatus(t: String) = statusRe.matches(t)
    fun isReset(t: String) = resetRe.matches(t)
    fun isRestart(t: String) = restartRe.matches(t)
    fun asksModel(t: String) = askModelRe.matches(t)
    fun isYes(t: String) = yesRe.matches(t)
    fun isNo(t: String) = noRe.matches(t)

    fun modelSwitch(t: String): Model? {
        val n = switchRe.find(t)?.groupValues?.get(1) ?: return null
        return when {
            n.startsWith("op") -> Model.OPUS
            n.startsWith("so") -> Model.SONNET
            else -> Model.HAIKU
        }
    }
}

/** Decides which actions need the user's yes. Pure logic, covered by unit tests. */
object Rules {
    private fun words(s: String): List<String> =
        s.lowercase(Locale.US).replace(Regex("['’]"), "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    private val negation = setOf("dont", "not", "never")
    private val sayVerbs = setOf("text", "message", "send", "tell", "reply", "respond", "say", "answer", "let", "ask")
    private val callVerbs = setOf("call", "phone", "dial", "ring")

    private fun indexOfRun(all: List<String>, run: List<String>): Int {
        if (run.isEmpty() || run.size > all.size) return -1
        for (i in 0..all.size - run.size) if (all.subList(i, i + run.size) == run) return i
        return -1
    }

    private fun names(all: List<String>, who: String): Boolean =
        words(who).any { it.length >= 2 && it in all }

    private fun numberSpoken(utterance: String, number: String): Boolean {
        val n = number.filter { it.isDigit() }.takeLast(10)
        return n.length >= 7 && utterance.filter { it.isDigit() }.contains(n)
    }

    /** True when the user themself just spoke both the recipient and these exact words. */
    fun userDictated(utterance: String, who: String, number: String, message: String): Boolean {
        val u = words(utterance)
        val m = words(message)
        val at = indexOfRun(u, m)
        if (at < 0) return false
        val rest = u.subList(0, at) + u.subList(at + m.size, u.size)
        if (rest.any { it in negation } || rest.none { it in sayVerbs }) return false
        return names(rest, who) || numberSpoken(utterance, number)
    }

    /** True when the user themself just asked to call this person. */
    fun userAskedToCall(utterance: String, who: String, number: String): Boolean {
        val u = words(utterance)
        if (u.any { it in negation } || u.none { it in callVerbs }) return false
        return names(u, who) || numberSpoken(utterance, number)
    }

    private const val VERBS = "send|post|publish|buy|purchase|pay|order|checkout|book|reserve|subscribe|delete|remove|erase|" +
        "uninstall|transfer|donate|confirm|submit|call|approve|authorize|unsubscribe|bid|rent|wipe"
    private val startRe = Regex("^($VERBS)\\b")
    private val phraseRe = Regex("\\b(place (your |my )?(order|bid)|buy now|pay now|check ?out|order now|book now|complete (purchase|order|booking)|" +
        "(slide|swipe|tap|hold) to (pay|buy|order|confirm|book|send)|factory reset|erase all|empty (trash|bin)|delete (all|account)|yes,? it'?s me)\\b")
    private val harmlessRe = Regex("^(order (history|details|status|again)|post code|call (history|log)|remove filters?|delivery|booked|send feedback)\\b")
    private val idRe = Regex("(^|_)(send|pay|buy|purchase|checkout|place_order)(_|$)")

    /** Does tapping something with this label likely send, spend, book or delete? */
    fun riskyLabel(label: String, viewId: String = ""): Boolean {
        val l = label.lowercase(Locale.US).trim()
        if (l.isNotEmpty()) {
            if (harmlessRe.containsMatchIn(l)) return false
            if (l.length <= 80 && phraseRe.containsMatchIn(l)) return true
            if (startRe.containsMatchIn(l) && l.split(Regex("\\s+")).size <= 6) return true
        }
        return idRe.containsMatchIn(viewId.lowercase(Locale.US))
    }

    /** Pressing enter in a message or comment box usually sends it. */
    fun enterSends(hint: String, viewId: String): Boolean =
        Regex("\\b(message|reply|comment|text message|sms|chat)\\b").containsMatchIn(hint.lowercase(Locale.US)) ||
            Regex("(message|compose|reply|comment|chat)").containsMatchIn(viewId.lowercase(Locale.US))

    fun riskyIntent(action: String, broadcast: Boolean): Boolean =
        broadcast || Regex("CALL|DELETE|UNINSTALL|INSTALL|CLEAR|RESET|WIPE|REBOOT|SHUTDOWN").containsMatchIn(action.uppercase(Locale.US))

    /** Glasses show plain text in a small box: strip markdown and cap length. */
    fun clean(s: String, max: Int): String {
        val t = s
            .replace(Regex("```[\\s\\S]*?```"), "[code]")
            .replace(Regex("\\[([^\\]]+)]\\((https?://[^)]+)\\)"), "$1")
            .replace(Regex("(\\*\\*|__|`)"), "")
            .replace(Regex("(?m)^#{1,6}\\s*"), "")
            .replace(Regex("(?m)^\\s*[-*]\\s+"), "• ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        return if (t.length > max) t.take(max - 1).trimEnd() + "…" else t
    }
}
