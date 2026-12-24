package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.ui.closedWhereCut
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The most tool calls one turn makes: the results of the last go back with a request to answer with what it has. */
const val MAX_TOOL_CALLS = 40

/** How long a conversation's title is, at most: the start of the first thing asked. */
private const val TITLE_LENGTH = 80

/** What the AI is told of a call the turn's Stop came before. */
internal const val CALL_NOT_MADE = "Not made: the person stopped the turn before this call."

/** What the AI is told of a change of a map another conversation's turn works on: one turn at a time changes a map. */
internal const val MAP_TAKEN = "Another of the person's conversations is working on that map right now, and only one changes a map at a time, so nothing changed. " +
    "Tell the person, who can ask again once that one is done."

/** What the AI is told of a call that was reading when Stop came. */
internal const val CALL_STOPPED = "Stopped before it finished: the person stopped the turn."

/** What the AI is told of a call whose outcome never came, as when Android closed Orbit in the middle of it. */
internal const val CALL_INTERRUPTED = "The turn ended before this call's outcome came, so it may or may not have been made. Read before changing it again."

/** What the AI is told of a call its tool gave up on, in its own time. */
internal const val CALL_TIMED_OUT = "The call took too long and was given up, so it may not have been made. Read before changing anything again."

/** What the AI is told of a call the person said no to. */
internal const val CALL_DECLINED = "The person said no, so nothing was done. Don't ask for it again unless they do."

/** What the AI is told after a turn's last call. */
internal const val LAST_CALL = "That was this turn's last tool call: answer now with what you have, and say what's left to do."

/** What the AI is told of a call past the turn's limit. */
internal const val CALL_OVER_THE_LIMIT = "Not made: this turn has made the $MAX_TOOL_CALLS tool calls a turn may. Answer with what you have, and say what's left to do."

/** What stands for the answer of a turn that ended after its tools' results, before the next question. */
internal const val ENDED_BEFORE_AN_ANSWER = "(The turn ended here, before an answer.)"

/** How a turn ends with its last answer cut short where it stopped: Stop, a failure as its connection dropped, or no more room. */
private val CUT_SHORT = setOf(TurnEnd.Stopped, TurnEnd.Failed, TurnEnd.OutOfRoom)

/**
 * What a conversation offers the AI: its system prompt, its tools and the
 * maker's own web search, the same for all its turns, since Claude's
 * thinking signatures cover them and the makers' caches start from them.
 * When it has to change, the conversation's kept reasoning goes with the
 * old one ([Conversation.withoutKept]).
 */
data class Offer(val system: String, val tools: List<ToolDefinition>, val webSearch: Boolean)

/** How a turn ended. */
enum class TurnEnd {
    /** The AI answered. */
    Answered,

    /** The person stopped it, or Orbit closed in the middle of it: every call it began has a result, "stopped" where none came. */
    Stopped,

    /** It failed: [Turn.error] says why while Orbit runs; read back, only that it failed. */
    Failed,

    /** The maker declined to answer: what it had begun to say was dropped. */
    Refused,

    /** The answer ran out of room. */
    OutOfRoom,

    /** The conversation no longer fits the model: a new conversation goes on. */
    ContextFull,

    /** The AI went on calling tools after the [MAX_TOOL_CALLS] a turn makes, when asked to answer: those calls weren't made. */
    Limit,
}

/** A step of a turn, under the answer that made it. */
data class TurnStep(
    /** The tool call it shows; null for a search the maker made itself. */
    val callId: String?,

    /** The answer that made it: its index in [Turn.messages]. */
    val answer: Int,

    val step: Step,
)

/**
 * A map a turn changed, with what its Undo needs: the panel offers Undo
 * while the map is still at [after] with no edit of the person's since,
 * and puts back [version].
 */
data class TurnChange(
    val mapId: String,

    /** The history version kept before the turn's first change to the map ("Before the assistant's changes"); null when none could be kept, and then there's no Undo, unless the turn [made] the map. */
    val version: String?,

    /** The map's revision before the turn's first change to it; null when the tool kept no version. */
    val before: Revision?,

    /** Its revision after the turn's last change to it. */
    val after: Revision,

    /**
     * Whether each of the turn's changes to the map started where the one
     * before it (or the version kept) left it: nothing else changed the map
     * in between, so Undo would take back the assistant's changes alone.
     * False when something did; null when it isn't known (a tool that didn't
     * say, or a turn kept before this was), and then there's no Undo.
     */
    val unbroken: Boolean? = null,

    /** The turn made it: Undo sends it to the trash while it's still at [after]. */
    val made: Boolean = false,
)

/** What a turn shows, in order: its answers' words and the steps under each. */
sealed interface Shown {
    /** An answer's words, `cut` short where the turn stopped, its connection dropped or it ran out of room, as the turn's last. */
    data class Answer(val text: String, val citations: List<Citation>, val searchSuggestions: String?, val cut: Boolean = false) : Shown {
        /** Its words as the panel draws them: cut short, without markdown left open where they stop ([closedWhereCut]); [text] stays as it came. */
        val markdown: String get() = if (cut) closedWhereCut(text) else text
    }

    data class Did(val step: Step) : Shown
}

/** One question of the person's and everything the assistant did for it. */
data class Turn(
    val id: String,

    /** What the person asked, with the files they added, as they wrote it. */
    val asked: ChatMessage.User,

    /** Where and when it was asked, as the AI was told it with the question ([SystemPrompt.context]). */
    val context: String,

    val place: TurnPlace,

    /** When it was asked, in milliseconds since 1970. */
    val started: Long,

    /** The connection that answered it. */
    val connectionId: String? = null,

    /** The answers and the tools' results, in order, after what was asked: what goes to the AI. */
    val messages: List<ChatMessage> = emptyList(),

    val steps: List<TurnStep> = emptyList(),

    /** The maps it changed: what "Changed 6 ideas · Undo" needs. */
    val changes: List<TurnChange> = emptyList(),

    /** The tokens its requests took, together. */
    val usage: Usage = Usage(),

    /** How it ended; null while it runs. */
    val end: TurnEnd? = null,

    /** Why it failed, while Orbit runs: never written. */
    val error: AssistantError? = null,

    /** Its changes were taken back with its Undo: it isn't offered again, whatever the maps hold later. */
    val takenBack: Boolean = false,

    /** What a newer version wrote in it, kept as it was. */
    internal val rest: JsonObject = JsonObject(emptyMap()),
) {
    /** The tool calls its answers made. */
    val calls: Int get() = messages.sumOf { (it as? ChatMessage.Assistant)?.toolCalls?.size ?: 0 }

    /**
     * How many ideas its steps added, changed, moved or removed on maps it
     * didn't make, for "Changed 6 ideas": each idea once, however many of its
     * changes the turn made (moved and given an icon, it's one idea changed),
     * followed across the new ids a new title gives it (added, then retitled,
     * it's one idea); the ideas a removal took, as many as went, but those the
     * turn added itself, which leave nothing behind (added, then removed, it's
     * none). What it put on a map it made is the making of it, "Made 1 map".
     */
    val changedIdeas: Int get() = ideasChanged().changed

    /**
     * Whether every idea the turn changed was one it added, then removed:
     * the maps are as they were, and its Undo would have nothing to take
     * back. False when it made a map, or changed one any other way.
     */
    val leftNothing: Boolean
        get() {
            val counted = ideasChanged()
            val done = steps.map { it.step }.filter { it.status == StepStatus.Done }
            return counted.changed == 0 && counted.cameAndWent > 0 && changes.none { it.made } && done.none { it.kind in OTHER_CHANGES }
        }

    /** What [changedIdeas] counts, and how many ideas the turn added, then removed, which it doesn't. */
    private fun ideasChanged(): IdeasChanged {
        val made = changes.filter { it.made }.map { it.mapId }.toSet()
        val changing = steps.map { it.step }.filter { it.kind in CHANGES && it.status == StepStatus.Done && it.mapId !in made }
        // Where each idea the turn changed is now, by its map and id, as the turn went: a call's renames come before the ideas it names.
        val ideas = mutableMapOf<Pair<String?, String>, Int>()
        val counted = mutableSetOf<Int>()
        val added = mutableSetOf<Int>()
        var next = 0
        var unnamed = 0
        var cameAndWent = 0

        for (step in changing) {
            step.renamed.forEach { (from, to) -> ideas.remove(step.mapId to from)?.let { ideas[step.mapId to to] = it } }

            when {
                // A removal that names the ideas it took: one the turn added leaves nothing, one it changed was counted, any other counts now.
                step.kind == StepKind.RemovedIdea && step.removed.isNotEmpty() -> step.removed.forEach { id ->
                    val idea = ideas.remove(step.mapId to id)

                    when {
                        idea == null -> unnamed += 1
                        idea in added -> {
                            counted -= idea
                            cameAndWent += 1
                        }
                    }
                }

                // One that doesn't (kept by an earlier version) names where its ideas were: they count as many as went.
                step.kind == StepKind.RemovedIdea || step.nodeIds.isEmpty() -> unnamed += step.count ?: 1

                else -> step.nodeIds.forEach { id ->
                    val idea = ideas.getOrPut(step.mapId to id) {
                        next++.also { new ->
                            if (step.kind == StepKind.AddedIdeas) {
                                added += new
                            }
                        }
                    }

                    counted += idea
                }
            }
        }

        return IdeasChanged(counted.size + unnamed, cameAndWent)
    }

    /** What the panel shows of it after the question: each answer's searches, its words, then its calls' steps. */
    fun shown(): List<Shown> {
        val shown = mutableListOf<Shown>()

        messages.forEachIndexed { index, message ->
            if (message is ChatMessage.Assistant) {
                steps.filter { it.answer == index && it.callId == null }.forEach { shown += Shown.Did(it.step) }

                val cut = end in CUT_SHORT && index == messages.lastIndex && message.toolCalls.isEmpty()
                val answer = Shown.Answer(message.text, message.citations, message.searchSuggestions, cut)

                // Cut right after its first markers ("**"), an answer has nothing to show.
                if (answer.markdown.isNotBlank()) {
                    shown += answer
                }

                message.toolCalls.forEach { call -> steps.firstOrNull { it.callId == call.id }?.let { shown += Shown.Did(it.step) } }
            }
        }

        // The answer still streaming has its searches and calls' steps here, before it's in the conversation.
        steps.filter { it.answer >= messages.size }.forEach { shown += Shown.Did(it.step) }
        return shown
    }

    /**
     * The turn as it can go to the AI again after it stopped, however it
     * stopped: each call its answers made gets a result, `missing` for those
     * that have none (every maker refuses a call left without one), its
     * results in the calls' order; a step still running gets `status`.
     */
    internal fun closed(missing: String = CALL_INTERRUPTED, status: StepStatus = StepStatus.Stopped): Turn {
        val closed = mutableListOf<ChatMessage>()
        var index = 0

        while (index < messages.size) {
            val message = messages[index]
            closed += message
            index += 1

            if (message is ChatMessage.Assistant && message.toolCalls.isNotEmpty()) {
                val given = (messages.getOrNull(index) as? ChatMessage.ToolResults)?.also { index += 1 }?.results.orEmpty()

                closed += ChatMessage.ToolResults(
                    message.toolCalls.map { call ->
                        given.firstOrNull { it.callId == call.id } ?: ToolResult(call.id, call.name, missing, isError = true)
                    },
                )
            }
        }

        return copy(
            messages = closed,
            steps = steps.map { if (it.step.status == StepStatus.Running) it.copy(step = it.step.copy(status = status)) else it },
        )
    }

    /**
     * The turn without the words its last answer had said as it stopped
     * short, as when the connection dropped: kept to show, but asked for
     * again in their place by Try again, since an answer can't go to the AI
     * to be gone on from. An answer with calls, or its maker's own record of
     * it, ended as it should, and stays; so do the steps of the answers
     * before.
     */
    internal fun withoutCutAnswer(): Turn {
        val last = messages.lastOrNull() as? ChatMessage.Assistant ?: return this

        if (last.toolCalls.isNotEmpty() || last.kept != null) {
            return this
        }

        val index = messages.lastIndex
        return copy(messages = messages.dropLast(1), steps = steps.filterNot { it.answer == index && it.callId == null })
    }

    /** What the AI gets of this turn: the question with where and when it was asked, then the answers and results. */
    internal fun forTheAi(): List<ChatMessage> =
        listOf(ChatMessage.User(listOf(context, asked.text).filter { it.isNotBlank() }.joinToString("\n\n"), asked.attachments)) + messages

    /** What a turn's line counts of the ideas it changed: those it changed, and those it added, then removed. */
    private class IdeasChanged(val changed: Int, val cameAndWent: Int)

    private companion object {
        /** The steps that change ideas, which the turn's line counts. */
        val CHANGES = setOf(
            StepKind.AddedIdeas,
            StepKind.ChangedIdea,
            StepKind.ChangedIcon,
            StepKind.MarkedIdea,
            StepKind.ChangedPriority,
            StepKind.ChangedDate,
            StepKind.MovedIdea,
            StepKind.PlacedIdea,
            StepKind.ReorderedIdeas,
            StepKind.RemovedIdea,
            StepKind.SetPicture,
            StepKind.AttachedFile,
        )

        /** The steps that change a map without a count of ideas: a link from one map to another, a branch made a map of its own. */
        val OTHER_CHANGES = setOf(StepKind.LinkedMaps, StepKind.SplitMap)
    }
}

/**
 * A model the model chip picked for a conversation: `model` of connection
 * `connectionId`'s maker, in place of the connection's own, while the
 * conversation goes on with that connection.
 */
data class PickedModel(val connectionId: String, val model: String)

/** A conversation as a list shows it, without reading it whole. */
data class ConversationSummary(
    val id: String,
    val mapId: String?,
    val title: String,

    /** When its last question was asked (or it was made), in milliseconds since 1970. */
    val changed: Long,

    /** Kept only in memory: see [Conversation.private]. */
    val private: Boolean,
)

/** A conversation with the assistant, on a map or on Home. */
data class Conversation(
    val id: String,

    /** The map whose conversations it's among; null for Home's. */
    val mapId: String?,

    /** When it was made, in milliseconds since 1970. */
    val created: Long,

    /** The connection picked for it (the panel's model chip); null for the default one. */
    val connectionId: String? = null,

    val turns: List<Turn> = emptyList(),

    /** It's on a private map, or read or changed one: kept only in memory, without web tools, and dropped when private maps lock. */
    val private: Boolean = false,

    /** The maps it read or changed, its own included: a map made private takes these off the storage. */
    val touched: Set<String> = emptySet(),

    /** The maps it made, which it changes without asking. */
    val made: Set<String> = emptySet(),

    /** The other maps the person let it change, by id, which it changes without asking again. */
    val approved: Set<String> = emptySet(),

    /** What it offers the AI, since its first turn. */
    val offer: Offer? = null,

    /** The model picked for it with the model chip, of the connection it was picked for, when it's another than that connection's own. */
    val model: PickedModel? = null,

    /** What a newer version wrote in it, kept as it was. */
    internal val rest: JsonObject = JsonObject(emptyMap()),
) {
    /** `connection` as this conversation goes on with it: with the model picked for it, when it was picked for that connection. */
    fun withModel(connection: Connection): Connection = model?.takeIf { it.connectionId == connection.id }?.let { connection.copy(model = it.model) } ?: connection

    /** The start of the first thing asked; empty for a conversation not begun. */
    val title: String
        get() = turns.firstOrNull()?.asked?.text.orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().let { line ->
            if (line.length > TITLE_LENGTH) line.take(TITLE_LENGTH - 1).trimEnd() + "…" else line
        }

    val changed: Long get() = turns.lastOrNull()?.started ?: created

    val summary: ConversationSummary get() = ConversationSummary(id, mapId, title, changed, private)

    /**
     * Everything that goes to the AI, each turn's question with its context;
     * a turn that ended after its tools' results says so before the next
     * question, since Mistral refuses the person's message right after a
     * tool's, and Claude and Gemini take turns in order.
     */
    internal fun forTheAi(): List<ChatMessage> = turns.flatMapIndexed { index, turn ->
        val ended = index < turns.lastIndex && turn.messages.lastOrNull() is ChatMessage.ToolResults
        turn.forTheAi() + listOfNotNull(ChatMessage.Assistant(ENDED_BEFORE_AN_ANSWER).takeIf { ended })
    }

    /** The conversation without its makers' records: it goes on as text, to whatever it's offered next. */
    internal fun withoutKept(): Conversation = copy(
        turns = turns.map { turn -> turn.copy(messages = turn.messages.map { if (it is ChatMessage.Assistant && it.kept != null) it.copy(kept = null) else it }) },
    )

    /**
     * The conversation with Claude's thinking left out of its answers'
     * records, their text, calls and searches kept as they came: what goes
     * on after Claude refused a thinking block's signature, from then on,
     * so later requests carry the history that worked.
     */
    internal fun withoutThinking(): Conversation = copy(
        turns = turns.map { turn ->
            turn.copy(
                messages = turn.messages.map { message ->
                    val kept = (message as? ChatMessage.Assistant)?.kept

                    if (message is ChatMessage.Assistant && kept != null && Makers.find(kept.makerId)?.family == ApiFamily.AnthropicMessages) {
                        message.copy(kept = kept.copy(raw = withoutThinking(kept.raw)))
                    } else {
                        message
                    }
                },
            )
        },
    )

    /**
     * Whether `address` came into the conversation from outside the AI, whole,
     * before the AI wrote it anywhere: in what the person wrote, in what a
     * tool gave back (a map, a file, a page), or among the pages a search
     * found. A failed call's result adds nothing, nor does the AI's own
     * writing, so an address it made up can't become one by coming back:
     * quoted in a refusal, echoed from its own call's input, or read back
     * from an idea it titled with it. Otherwise text it read could have
     * Orbit fetch an address carrying a map's words to a site of its
     * choosing.
     */
    internal fun brought(address: String): Boolean {
        if (address.isBlank()) {
            return false
        }

        for (turn in turns) {
            // The person's words, and the text files they added: what they brought.
            if (mentions(turn.asked.text, address) || (turn.asked.attachments + turn.asked.originals).any { it.mentions(address) }) {
                return true
            }

            for (message in turn.messages) {
                when (message) {
                    is ChatMessage.User -> if (mentions(message.text, address)) {
                        return true
                    }

                    is ChatMessage.Assistant -> {
                        // What it wrote first, before or beside its own searches, is never what came from outside.
                        if (wrote(message, address)) {
                            return false
                        }

                        if (message.citations.any { it.url == address } || searchResults(message.kept?.raw).any { it == address }) {
                            return true
                        }
                    }

                    // A tool's successful result, and the text files it gave back, as a map's file look_at read.
                    is ChatMessage.ToolResults -> if (message.results.any { !it.isError && (mentions(it.text, address) || it.attachments.any { file -> file.mentions(address) }) }) {
                        return true
                    }
                }
            }
        }

        return false
    }
}

/** The characters an address can't end next to in text: whatever markdown, HTML or a sentence puts around one. */
private val AROUND = " \t\r\n<>()[]{}\"'`|,;".toSet()

/** Whether this is a text file that has `address` in it whole. */
private fun Attachment.mentions(address: String): Boolean = isText && mentions(bytes.decodeToString(), address)

/** Whether `address` is in `text` whole: not only the start of a longer one, nor the end of one. */
internal fun mentions(text: String, address: String): Boolean {
    var from = text.indexOf(address)

    while (from >= 0) {
        val before = text.getOrNull(from - 1)
        val after = text.getOrNull(from + address.length)
        // A sentence's own end after it: a full stop or a colon, followed by a space or the end.
        val ends = after == null || after in AROUND || after in ".:!?" && text.getOrNull(from + address.length + 1).let { it == null || it in AROUND }

        if ((before == null || before in AROUND) && ends) {
            return true
        }

        from = text.indexOf(address, from + 1)
    }

    return false
}

/** Whether the AI wrote `address` anywhere in `answer`, as any part of anything: its words, a tool's name, or a call's arguments, as sent or unescaped. */
private fun wrote(answer: ChatMessage.Assistant, address: String): Boolean =
    answer.text.contains(address) || answer.toolCalls.any { call -> call.name.contains(address) || call.arguments.contains(address) || strings(call.input).any { it.contains(address) } }

/** Every string in `element`, its objects' keys included. */
private fun strings(element: JsonElement?): Sequence<String> = when (element) {
    is JsonPrimitive -> if (element.isString) sequenceOf(element.content) else emptySequence()
    is JsonArray -> element.asSequence().flatMap(::strings)
    is JsonObject -> element.keys.asSequence() + element.values.asSequence().flatMap(::strings)
    else -> emptySequence()
}

/** The pages Claude's own web search found, in its answer as it came (`web_search_tool_result` blocks). */
private fun searchResults(raw: JsonElement?): List<String> = (raw as? JsonArray).orEmpty().flatMap { block ->
    val fields = block as? JsonObject

    if (fields?.string("type") != "web_search_tool_result") {
        emptyList()
    } else {
        (fields["content"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("url") as? JsonPrimitive)?.takeIf { url -> url.isString }?.content }
    }
}

/** The tokens it took, in and out: what a turn shows, and what its budget counts ([TURN_TOKEN_BUDGET]). */
val Usage.total: Long get() = input + output

internal operator fun Usage.plus(other: Usage?): Usage =
    if (other == null) this else Usage(input + other.input, output + other.output, cachedInput + other.cachedInput, reasoning + other.reasoning, estimated || other.estimated)
