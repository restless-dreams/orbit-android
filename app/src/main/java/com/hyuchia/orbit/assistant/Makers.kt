package com.hyuchia.orbit.assistant

/** The four APIs Orbit speaks: each maker answers on one of them, through its client ([MakerClients]). */
enum class ApiFamily {
    /** Anthropic's Messages API: `POST {base}/messages`. */
    AnthropicMessages,

    /** OpenAI's Responses API, which xAI speaks too: `POST {base}/responses`, kept stateless (`store: false`). */
    OpenAiResponses,

    /** The OpenAI-compatible Chat Completions API most others speak: `POST {base}/chat/completions`. */
    ChatCompletions,

    /** Gemini's `streamGenerateContent`: `POST {base}/models/{model}:streamGenerateContent?alt=sse`. */
    GeminiGenerateContent,
}

/** How a maker's reasoning goes back to it next turn: kept opaque, with the message it came with ([Kept]). */
enum class ReasoningCarry {
    /** Claude's thinking and redacted thinking blocks, signed: sent back whole, unchanged and in order. */
    ThinkingBlocks,

    /** Encrypted reasoning items (OpenAI's and xAI's Responses): sent back before the items they led to. */
    EncryptedItems,

    /** `reasoning_content` on the assistant's message (DeepSeek, Kimi): required back whenever tools are on. */
    ReasoningContent,

    /** OpenRouter's `reasoning_details`: sent back unmodified, in order. */
    ReasoningDetails,

    /** Mistral's thinking chunks in the message's content, with their signatures. */
    ThinkingChunks,

    /** Gemini's thought signatures, on the parts they came on, which are never merged or split. */
    ThoughtSignatures,

    /** Whatever reasoning fields an OpenAI-compatible server sent, back as they came. */
    AsReceived,
}

/** What a maker's subscriptions include for its API keys: a line Settings shows beside "Get a key". */
enum class IncludedCredits {
    None,

    /** Claude's Max, Ultra and Team plans include monthly API credits, spent through a key from the linked Console organization. */
    ClaudeMaxUltraTeam,

    /** Google AI Pro and Ultra include monthly Google Cloud credits, claimed in AI Studio for a paid-tier key. */
    GoogleAiProUltra,

    /** Mistral's plans include monthly usage shared with the API (Pro lists $15 a month). */
    MistralPlans,
}

/**
 * What a maker does with what people send, as far as Orbit knows: the
 * requests go with `store: false` wherever an API would keep them, but
 * every maker keeps what it receives for a while under its own terms
 * (abuse monitoring, at least).
 */
enum class DataUse {
    /** Kept under the maker's own terms, which Orbit hasn't researched in detail. */
    OwnTerms,

    /**
     * Gemini: on the free tier, people at Google may read what's sent and
     * answered, and Google asks not to send anything sensitive,
     * confidential or personal; the paid tier keeps it under its terms.
     */
    FreeTierReviewed,
}

/** The maker's own web search, as each API offers it, which a turn asks for with [TurnRequest.webSearch]. */
enum class WebSearch {
    None,

    /** Anthropic's `web_search` server tool. */
    AnthropicServerTool,

    /** The Responses API's `web_search` tool (OpenAI, xAI). */
    ResponsesTool,

    /** OpenRouter's `openrouter:web_search` server tool, beside the function tools. */
    OpenRouterServerTool,

    /** Gemini's `googleSearch` tool, whose results come with Search Suggestions people must be shown. */
    GoogleSearch,
}

/** How a Chat Completions maker takes a PDF in a message. */
enum class ChatPdfs {
    /** It doesn't: the conversation sends the pages as pictures instead, or says it can't. */
    None,

    /** OpenAI's `file` part with a data URL (OpenRouter, which reads them for any model). */
    FilePart,

    /** Mistral's `document_url` chunk with a data URL, read through its OCR. */
    DocumentUrl,
}

/** Where pictures a tool returned go, in a Chat Completions conversation, whose tool messages hold only text on most servers. */
enum class ToolPictures {
    /** In the tool's own message (DeepSeek). */
    InToolMessage,

    /** In one user message after all of the turn's tool messages. */
    AfterToolResults,

    /** Nowhere: the tool's text says so (Mistral, which refuses a user message right after a tool's). */
    NotSent,
}

/** How a maker's tool schemas have to be written, from the JSON Schema Orbit's tools declare ([Schemas]). */
enum class SchemaDialect {
    /** As declared. */
    Full,

    /** Moonshot's MFJS: no `title`, `$comment`, `format`, `exclusiveMinimum`, `exclusiveMaximum` or `prefixItems`. */
    Moonshot,

    /** Gemini's subset of JSON Schema (`parametersJsonSchema`). */
    Gemini,
}

/** What a Chat Completions maker does differently from OpenAI's own. */
data class ChatQuirks(
    val pdfs: ChatPdfs = ChatPdfs.None,
    val toolPictures: ToolPictures = ToolPictures.AfterToolResults,
    val schema: SchemaDialect = SchemaDialect.Full,

    /** OpenRouter: fail rather than reach a provider that would silently drop the tools (`provider.require_parameters`). */
    val requireTools: Boolean = false,
)

/**
 * A model a maker recommends, with what it reads besides text, and what the
 * assistant's model chip calls it beside its maker's mark (`short`): its
 * name without the AI's where that adds nothing ("K3.1 Pro Highspeed",
 * "Opus 5.5"), else its whole name ("Mistral Small 4"). `adaptiveThinking`
 * is whether it takes Claude's adaptive thinking, as its maker lists it.
 */
data class Model(val id: String, val name: String, val pictures: Boolean = true, val pdfs: Boolean = true, val short: String = name, val adaptiveThinking: Boolean? = null)

/**
 * An AI maker Orbit connects to with the person's own API key (no sign-ins:
 * the owner's choice). Its [id] is kept in each connection's settings, so
 * it's never renamed. Names are the makers' own, the same in every language.
 */
data class Maker(
    val id: String,

    /** What people know the AI as: Claude, ChatGPT, Gemini. */
    val product: String,

    /** Who makes it: Anthropic, OpenAI, Google. */
    val company: String,

    val family: ApiFamily,

    /**
     * The addresses its API answers on, the usual one first (a region's
     * own after it), each without a trailing slash. Empty for an
     * OpenAI-compatible server, whose address the person types.
     */
    val baseUrls: List<String>,

    /** Where people make a key, opened in a Custom Tab; null when Orbit can't know (an OpenAI-compatible server). */
    val keyPage: String?,

    val credits: IncludedCredits,

    /** The models to offer first, the recommended one first. */
    val recommended: List<Model>,

    /** Whether it reads pictures; a model of its may still not ([Model.pictures], [ModelChoice.pictures]). */
    val pictures: Boolean,

    /** Whether it reads PDFs as documents; otherwise the conversation sends their pages as pictures. */
    val pdfs: Boolean,

    /** The picture types it takes: others are converted before they're sent. */
    val pictureTypes: Set<String> = setOf("image/jpeg", "image/png", "image/webp", "image/gif"),

    val webSearch: WebSearch,
    val reasoning: ReasoningCarry,

    /** What the maker does with what it's sent, where Orbit knows. */
    val dataUse: DataUse = DataUse.OwnTerms,

    /** Set for the Chat Completions makers. */
    val chat: ChatQuirks? = null,

    /**
     * What its models' names start with that the chip leaves out beside its
     * mark, as its recommended ones' [Model.short] do ("Claude "): a model
     * from "more models" goes by "Fable 5.2" there too.
     */
    val modelPrefix: String? = null,
) {
    /** Whether the person types the address: the OpenAI-compatible server. */
    val customAddress: Boolean get() = baseUrls.isEmpty()
}

/** The makers Orbit connects to, as researched on 19 Nov 2026 (`providers.md`): each connects with an API key. */
object Makers {
    val anthropic = Maker(
        id = "anthropic",
        product = "Claude",
        company = "Anthropic",
        family = ApiFamily.AnthropicMessages,
        baseUrls = listOf("https://api.anthropic.com/v1"),
        keyPage = "https://platform.claude.com/settings/keys",
        credits = IncludedCredits.ClaudeMaxUltraTeam,
        recommended = listOf(
            Model("claude-opus-5-5", "Claude Opus 5.5", short = "Opus 5.5", adaptiveThinking = true),
            Model("claude-sonnet-5-5", "Claude Sonnet 5.5", short = "Sonnet 5.5", adaptiveThinking = true),
            Model("claude-haiku-5-5", "Claude Haiku 5.5", short = "Haiku 5.5", adaptiveThinking = true),
        ),
        pictures = true,
        pdfs = true,
        webSearch = WebSearch.AnthropicServerTool,
        reasoning = ReasoningCarry.ThinkingBlocks,
        modelPrefix = "Claude ",
    )

    val openAi = Maker(
        id = "openai",
        product = "ChatGPT",
        company = "OpenAI",
        family = ApiFamily.OpenAiResponses,
        baseUrls = listOf("https://api.openai.com/v1"),
        keyPage = "https://platform.openai.com/api-keys",
        credits = IncludedCredits.None,
        recommended = listOf(
            Model("gpt-6.2-sol", "GPT-6.2 Sol"),
            Model("gpt-6.2-astra", "GPT-6.2 Astra"),
            Model("gpt-6.1-terra", "GPT-6.1 Terra"),
            Model("gpt-6-luna", "GPT-6 Luna"),
        ),
        pictures = true,
        pdfs = true,
        webSearch = WebSearch.ResponsesTool,
        reasoning = ReasoningCarry.EncryptedItems,
    )

    val gemini = Maker(
        id = "gemini",
        product = "Gemini",
        company = "Google",
        family = ApiFamily.GeminiGenerateContent,
        baseUrls = listOf("https://generativelanguage.googleapis.com/v1beta"),
        keyPage = "https://aistudio.google.com/apikey",
        credits = IncludedCredits.GoogleAiProUltra,
        recommended = listOf(
            Model("gemini-4-hydrogen", "Gemini 4 Hydrogen"),
            Model("gemini-4-carbon", "Gemini 4 Carbon"),
            Model("gemini-3.8-flash", "Gemini 3.8 Flash"),
            Model("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite"),
        ),
        pictures = true,
        pdfs = true,
        pictureTypes = setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif"),
        // Google's terms ask that its Search Suggestions be shown with what its search grounded: off until the panel shows them.
        webSearch = WebSearch.None,
        dataUse = DataUse.FreeTierReviewed,
        reasoning = ReasoningCarry.ThoughtSignatures,
    )

    val xAi = Maker(
        id = "xai",
        product = "Grok",
        company = "xAI",
        family = ApiFamily.OpenAiResponses,
        baseUrls = listOf("https://api.x.ai/v1", "https://us.api.x.ai/v1"),
        keyPage = "https://console.x.ai/team/default/api-keys",
        credits = IncludedCredits.None,
        recommended = listOf(
            Model("grok-4.7", "Grok 4.7", pdfs = false),
            Model("grok-4.3", "Grok 4.3", pdfs = false),
        ),
        pictures = true,
        // Grok searches an attached file (a paid server-side search) rather than reading it: its pages go as pictures.
        pdfs = false,
        pictureTypes = setOf("image/jpeg", "image/png"),
        webSearch = WebSearch.ResponsesTool,
        reasoning = ReasoningCarry.EncryptedItems,
    )

    val mistral = Maker(
        id = "mistral",
        product = "Mistral",
        company = "Mistral AI",
        family = ApiFamily.ChatCompletions,
        baseUrls = listOf("https://api.mistral.ai/v1", "https://api.eu.mistral.ai/v1", "https://api.us.mistral.ai/v1"),
        keyPage = "https://console.mistral.ai/api-keys",
        credits = IncludedCredits.MistralPlans,
        recommended = listOf(
            Model("mistral-large-4", "Mistral Large 4"),
            Model("mistral-small-2603", "Mistral Small 4"),
        ),
        pictures = true,
        pdfs = true,
        pictureTypes = setOf("image/jpeg", "image/png", "image/webp", "image/gif"),
        // Mistral searches only through its Conversations API, not Chat Completions.
        webSearch = WebSearch.None,
        reasoning = ReasoningCarry.ThinkingChunks,
        chat = ChatQuirks(pdfs = ChatPdfs.DocumentUrl, toolPictures = ToolPictures.NotSent),
    )

    val deepSeek = Maker(
        id = "deepseek",
        product = "DeepSeek",
        company = "DeepSeek",
        family = ApiFamily.ChatCompletions,
        baseUrls = listOf("https://api.deepseek.com"),
        keyPage = "https://platform.deepseek.com/api_keys",
        credits = IncludedCredits.None,
        recommended = listOf(
            Model("deepseek-flash", "DeepSeek V4.1 Flash", pdfs = false, short = "V4.1 Flash"),
            Model("deepseek-v4-pro", "DeepSeek V4 Pro", pictures = false, pdfs = false, short = "V4 Pro"),
        ),
        pictures = true,
        // PDFs reach DeepSeek only through its Files API: their pages go as pictures.
        pdfs = false,
        // Its search mixed with function tools isn't documented: not offered until it's been tried.
        webSearch = WebSearch.None,
        reasoning = ReasoningCarry.ReasoningContent,
        chat = ChatQuirks(toolPictures = ToolPictures.InToolMessage),
        modelPrefix = "DeepSeek ",
    )

    val kimi = Maker(
        id = "kimi",
        product = "Kimi",
        company = "Moonshot AI",
        family = ApiFamily.ChatCompletions,
        baseUrls = listOf("https://api.moonshot.ai/v1", "https://api.moonshot.cn/v1"),
        keyPage = "https://platform.kimi.ai/console/api-keys",
        credits = IncludedCredits.None,
        recommended = listOf(
            Model("kimi-k3.1-pro", "Kimi K3.1 Pro", pdfs = false, short = "K3.1 Pro"),
            Model("kimi-k3.1-pro-highspeed", "Kimi K3.1 Pro Highspeed", pdfs = false, short = "K3.1 Pro Highspeed"),
            Model("kimi-k3", "Kimi K3", pdfs = false, short = "K3"),
        ),
        pictures = true,
        pdfs = false,
        pictureTypes = setOf("image/jpeg", "image/png", "image/webp", "image/gif"),
        // The $web_search builtin is gone; Kimi's search is a Responses tool, and Orbit talks to Kimi through Chat Completions.
        webSearch = WebSearch.None,
        reasoning = ReasoningCarry.ReasoningContent,
        chat = ChatQuirks(schema = SchemaDialect.Moonshot),
        modelPrefix = "Kimi ",
    )

    val openRouter = Maker(
        id = "openrouter",
        product = "OpenRouter",
        company = "OpenRouter",
        family = ApiFamily.ChatCompletions,
        baseUrls = listOf("https://openrouter.ai/api/v1"),
        keyPage = "https://openrouter.ai/settings/keys",
        credits = IncludedCredits.None,
        recommended = listOf(Model("openrouter/auto", "Auto Router")),
        pictures = true,
        // OpenRouter reads PDFs for any model, parsing them first for models that can't.
        pdfs = true,
        webSearch = WebSearch.OpenRouterServerTool,
        reasoning = ReasoningCarry.ReasoningDetails,
        chat = ChatQuirks(pdfs = ChatPdfs.FilePart, requireTools = true),
    )

    /** Any server that speaks Chat Completions at an `https://` address: Groq, Z.ai, Qwen, a local server behind HTTPS. */
    val openAiCompatible = Maker(
        id = "openai-compatible",
        product = "OpenAI-compatible",
        company = "OpenAI-compatible",
        family = ApiFamily.ChatCompletions,
        baseUrls = emptyList(),
        keyPage = null,
        credits = IncludedCredits.None,
        recommended = emptyList(),
        pictures = true,
        pdfs = false,
        webSearch = WebSearch.None,
        reasoning = ReasoningCarry.AsReceived,
        chat = ChatQuirks(),
    )

    /** Every maker, in the order Settings offers them: the OpenAI-compatible server last. */
    val all: List<Maker> = listOf(anthropic, openAi, gemini, xAi, mistral, deepSeek, kimi, openRouter, openAiCompatible)

    /** The maker whose [Maker.id] is `id`, or null for one this version doesn't know (a newer Orbit's). */
    fun find(id: String): Maker? = all.firstOrNull { it.id == id }
}
