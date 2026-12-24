package com.hyuchia.orbit.assistant

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.Collections

/** The connection the session's tests talk through: a fake one, to a maker that's never reached. */
val testConnection = Connection("2f9c4a5e-0000-4000-8000-00000000000a", Makers.anthropic.id, "claude-opus-5-5", "https://api.anthropic.com/v1")

/** A fake key no maker ever issued. */
val testKey: Secret = Secret.of(FAKE_KEY)!!

/** The connections, with `client` as their maker's: the key comes out for each request, as the real ones' does, and not while the phone is `locked`. */
class FakeMakers(var connection: Connection? = testConnection, val client: MakerClient, private val onDropped: () -> Unit = {}) : TurnMakers {
    var keysGiven = 0

    /** How many times the turn let go of its key, and the makers' connections were to close. */
    var drops = 0

    /** Whether a key is out now. */
    var holding = false

    var locked = false

    override suspend fun connection(id: String?): Connection? = connection

    override suspend fun <T> withKey(connection: Connection, block: suspend (Secret) -> T): T {
        if (locked) {
            throw AssistantFailure(AssistantError.PhoneLocked)
        }

        keysGiven += 1
        holding = true

        try {
            return block(testKey.forAddress(connection.baseUrl))
        } finally {
            holding = false
        }
    }

    override fun client(connection: Connection): MakerClient = client

    override fun dropped() {
        drops += 1
        onDropped()
    }
}

/** A maker that answers each request with the next answer it's given, keeping the requests to look at. */
class ScriptedMaker : MakerClient {
    val requests: MutableList<TurnRequest> = Collections.synchronizedList(mutableListOf())

    /** The AI each request went to, by its connection. */
    val sentTo: MutableList<Connection> = Collections.synchronizedList(mutableListOf())

    private val answers = ArrayDeque<(TurnRequest) -> Flow<TurnEvent>>()

    fun then(answer: (TurnRequest) -> Flow<TurnEvent>) = apply { answers += answer }

    /** It answers `text`. */
    fun answers(text: String) = then { flowOf(TurnEvent.Text(text), finished(ChatMessage.Assistant(text), StopReason.Done)) }

    /** It calls `calls`, after saying `text`, as `model` (the one asked for, unless it says). */
    fun calls(vararg calls: ToolCall, text: String = "", model: String? = null) = then { request ->
        flowOf(TurnEvent.Text(text), finished(ChatMessage.Assistant(text, calls.toList(), kept("calls", model ?: request.model)), StopReason.ToolCalls))
    }

    /** It says `text`, then nothing more until it's stopped. */
    fun hangs(text: String, started: CompletableDeferred<Unit> = CompletableDeferred()) = then {
        flow {
            emit(TurnEvent.Text(text))
            started.complete(Unit)
            awaitCancellation()
        }
    }

    /** It fails with `error`, after saying `text`. */
    fun fails(error: AssistantError, text: String = "") = then { flowOf(TurnEvent.Text(text), TurnEvent.Failed(error, ChatMessage.Assistant(text))) }

    override suspend fun models(connection: Connection, key: Secret): List<ModelChoice> = emptyList()

    override fun turn(connection: Connection, key: Secret, request: TurnRequest): Flow<TurnEvent> {
        requests += request
        sentTo += connection
        return answers.removeFirstOrNull()?.invoke(request) ?: emptyFlow()
    }

    companion object {
        fun finished(message: ChatMessage.Assistant, stop: StopReason) = TurnEvent.Finished(message, stop, Usage(input = 100, output = 10))

        /** A record of an answer as its maker kept it: signed, so it goes back only as it came. */
        fun kept(name: String, model: String = testConnection.model) = Kept(testConnection.makerId, testConnection.baseUrl, Json.parseToJsonElement("""[{"type":"thinking","signature":"sig-$name"}]"""), model)

        fun call(id: String, name: String, input: String = "{}") = ToolCall(id, name, inputOf(input), input)

        private fun flowOf(vararg events: TurnEvent): Flow<TurnEvent> = flow { events.forEach { emit(it) } }
    }
}

/** A tool the tests define: what it asks, what it does, and what it shows. */
class FakeTool(
    name: String,
    readOnly: Boolean = true,
    private val kind: StepKind = if (readOnly) StepKind.ReadMap else StepKind.ChangedIdea,
    private val names: (JsonObject) -> String? = { null },
    private val asks: (JsonObject) -> Approval? = { null },
    private val does: suspend (JsonObject, ToolCallContext) -> ToolOutcome = { _, _ -> ToolOutcome(true, "Done.", !readOnly, Step(kind)) },
) : AssistantTool {
    override val definition = ToolDefinition(name, "A tool.", Json.parseToJsonElement("""{"type":"object","properties":{"map":{"type":"string"}}}""").jsonObject, readOnly, destructive = false)

    val ran: MutableList<JsonObject> = Collections.synchronizedList(mutableListOf())

    override fun preview(input: JsonObject, context: ToolCallContext): Step = Step(kind, mapId = names(input), status = StepStatus.Running)

    override suspend fun approval(input: JsonObject, context: ToolCallContext): Approval? = asks(input)

    override suspend fun run(input: JsonObject, context: ToolCallContext): ToolOutcome {
        ran += input
        return does(input, context)
    }
}

/** Private maps as the tests set them: `private` are, `locked` while they're locked. */
class FakePrivateMaps : PrivateMapsSeen {
    val private: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    var locked = false
    val locks = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    override fun isPrivate(mapId: String): Boolean = mapId in private

    override fun hidden(mapId: String): Boolean = mapId in private && locked

    override val newlyLocked: Flow<Unit> = locks

    fun lock() {
        locked = true
        locks.tryEmit(Unit)
    }
}

/** The person lets the assistant do everything but private maps, as Settings starts. */
val everything = Allowances(readOtherMaps = true, changeOtherMaps = true, web = true, privateMaps = false)

/** Where the tests' turns are asked: on the map "trip". */
val onTrip = Where(TurnPlace("trip", "flights", null), "Trip", listOf("Trip", "Flights"))
