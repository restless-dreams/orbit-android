package com.hyuchia.orbit.assistant

import kotlinx.serialization.json.JsonObject

/** A tool's or a field's name, as Orbit's map tools write them, in snake case: an idea's title never starts a sentence with one. */
private const val NAME = "[a-z][a-z0-9_]*"

/** An idea, as Orbit's map tools name one at the start of a sentence: `"Mom needs a ride" #mom-needs-a-ride`. */
private const val IDEA = "\".*\" #\\S+"

/**
 * Why Orbit's map tools didn't carry out a call, as their result tells the
 * AI, in the order they're read: the first that fits names the
 * [StepFailure] its step says, in the app's words. They're the library's
 * own sentences (its map tools' `CallError`s and `InputError`s) and the
 * page's refusal, which can name the map's ideas and what the AI gave, so
 * they're read only for their shape, the start of each, and never shown or
 * logged. Each is anchored where an idea's title can't reach: on a tool's
 * or a field's name in snake case, on an idea as Orbit names one, or on
 * Orbit's own words. The page's protocol examples hold the library's real
 * sentences, one for each reason, which ProtocolTest reads with these: a
 * later Orbit that words one otherwise fails there, and until then, its step
 * says only that something went wrong.
 */
private val FAILURES: List<Pair<Regex, StepFailure>> = listOf(
    // The map on screen, or its text, can't take changes now: the page's refusal, and the library's for a map it can only read.
    Regex("""^The map can't be changed right now\b""") to StepFailure.MapLocked,
    Regex("""^$NAME isn't available: this map can only be read\b""") to StepFailure.MapLocked,
    Regex("""^This map was written for a newer version of Orbit\b""") to StepFailure.MapNotChanged,
    Regex("""^There's no map to read yet\b""") to StepFailure.Interrupted,
    Regex("""^show_node only works on a map on screen\b""") to StepFailure.NotOnScreen,
    Regex("""^There's no tool """") to StepFailure.NoSuchTool,

    // An idea it names: none has that id or title, or the one it had was removed, or several have it.
    Regex("""^No node has the id """") to StepFailure.NoSuchIdea,
    Regex("""^$NAME names #\S+, but ".*" was removed\.""") to StepFailure.NoSuchIdea,
    Regex("""^.+ isn't a child of $IDEA\. Its children:""") to StepFailure.NoSuchIdea,
    Regex("""^link .+ points at no node\.""") to StepFailure.NoSuchIdea,
    Regex("""^\d+ nodes are called """") to StepFailure.UnclearIdea,
    Regex("""^#\S+ has named two nodes this session:""") to StepFailure.UnclearIdea,

    // The ideas add_nodes was given, as a list.
    Regex("""^outline (doesn't read cleanly|takes the nodes|has no nodes)\b""") to StepFailure.OutlineUnreadable,
    Regex("""^Line \d+ of outline has an item without a title\.""") to StepFailure.OutlineUnreadable,

    // A shape the map can't take, and what Orbit took and couldn't carry out: sentences that start with the idea.
    Regex("""^$IDEA is the root[:,] """) to StepFailure.CantArrange,
    Regex("""^$IDEA can't go under (itself|$IDEA, which is inside it)\.""") to StepFailure.CantArrange,
    Regex("""^$IDEA has no children to reorder\.""") to StepFailure.CantArrange,
    Regex("""^$IDEA couldn't be (changed|moved|removed)\.""") to StepFailure.CouldNotDo,

    // What a call needs and left out: a field, something to change, where to move an idea, the children an order leaves out.
    Regex("""^$NAME needs \S""") to StepFailure.LeftOut,

    // What it gave that Orbit doesn't take: a field it doesn't have, a value of another kind, one that isn't a date, a color, an emoji, an address.
    Regex("""^$NAME has no field """") to StepFailure.NotTaken,
    Regex("""^$NAME got $NAME twice\b""") to StepFailure.NotTaken,
    Regex("""^$NAME's input isn't valid JSON\b""") to StepFailure.NotTaken,
    Regex("""^$NAME takes \S""") to StepFailure.NotTaken,
    Regex("""^$NAME can't take """") to StepFailure.NotTaken,
    Regex("""^$NAME is both given and in clear\b""") to StepFailure.NotTaken,
    Regex("""^$NAME can't (play|show) """") to StepFailure.NotTaken,
    Regex("""^text can't be empty\b""") to StepFailure.NotTaken,
    Regex("""^order lists $IDEA twice\b""") to StepFailure.NotTaken,
    Regex("""^".*" isn't (a date|a CSS color|an address the map can open)\b""") to StepFailure.NotTaken,

    // Orbit took the call and couldn't carry it out.
    Regex("""^Nothing could be added under $IDEA\.""") to StepFailure.CouldNotDo,
    Regex("""^Orbit couldn't carry out $NAME:""") to StepFailure.CouldNotDo,
)

/** Why Orbit's map tools didn't carry out a call whose result for the AI is `text`, in the app's words; null when that isn't known. */
internal fun failureIn(text: String): StepFailure? = FAILURES.firstOrNull { (sentence, _) -> sentence.containsMatchIn(text) }?.second

/**
 * What the log says of `call` that didn't work, in Orbit's own words alone:
 * the tool's name and the fields it takes that the AI gave, as Orbit
 * offered them (`offered`), and how many others it gave; why, as its step
 * says it (`failure`), or the kind of exception `thrown` and where in the
 * code. Never what the AI gave in the fields, a name it made up, a map's
 * words or a key.
 */
internal fun failedCall(call: ToolCall, offered: ToolDefinition?, failure: StepFailure?, thrown: Throwable?): String {
    val takes = (offered?.inputSchema?.get("properties") as? JsonObject)?.keys.orEmpty()
    val given = call.input?.keys.orEmpty()
    val known = given.filter { it in takes }
    val others = (given.size - known.size).takeIf { it > 0 }?.let { "$it other" }
    val fields = (known + listOfNotNull(others)).joinToString(", ").ifEmpty { "none" }
    val cause = thrown?.let { " (${it.javaClass.name}, at ${it.stackTrace.firstOrNull() ?: "an unknown place"})" }.orEmpty()
    return "${offered?.name ?: "a tool Orbit didn't offer"}, ${failure?.name ?: "for a reason Orbit doesn't know"}$cause; fields: $fields"
}
