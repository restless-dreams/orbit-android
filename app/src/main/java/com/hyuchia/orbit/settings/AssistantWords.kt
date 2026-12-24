package com.hyuchia.orbit.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.hyuchia.orbit.R
import com.hyuchia.orbit.assistant.AssistantError
import com.hyuchia.orbit.assistant.Connection
import com.hyuchia.orbit.assistant.IncludedCredits
import com.hyuchia.orbit.assistant.Maker
import com.hyuchia.orbit.assistant.Makers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What sets a model apart, among its maker's: a line under its name as one is chosen. */
private enum class ModelLine { Recommended, MostCapable, Balanced, Fast, Faster, Fastest, Earlier, Auto }

/** The lines of the makers' models Orbit knows, from what each maker says of them (providers.md, 19 Nov 2026). */
private val MODEL_LINES = mapOf(
    "claude-opus-5-5" to ModelLine.Recommended,
    "claude-sonnet-5-5" to ModelLine.Balanced,
    "claude-haiku-5-5" to ModelLine.Fastest,
    "gpt-6.2-sol" to ModelLine.Recommended,
    "gpt-6.2-astra" to ModelLine.MostCapable,
    "gpt-6.1-terra" to ModelLine.Fast,
    "gpt-6-luna" to ModelLine.Fastest,
    "gemini-4-hydrogen" to ModelLine.Recommended,
    "gemini-4-carbon" to ModelLine.MostCapable,
    "gemini-3.8-flash" to ModelLine.Fast,
    "gemini-3.5-flash-lite" to ModelLine.Fastest,
    "grok-4.7" to ModelLine.Recommended,
    "grok-4.3" to ModelLine.Fast,
    "mistral-large-4" to ModelLine.Recommended,
    "mistral-small-2603" to ModelLine.Fast,
    "deepseek-flash" to ModelLine.Recommended,
    // DeepSeek says V4.1 Flash beats V4 Pro, which reads no pictures and costs more.
    "deepseek-v4-pro" to ModelLine.Earlier,
    "kimi-k3.1-pro" to ModelLine.Recommended,
    // Two to three times as fast as K3.1 Pro, at twice its price.
    "kimi-k3.1-pro-highspeed" to ModelLine.Faster,
    "kimi-k3" to ModelLine.Earlier,
    "openrouter/auto" to ModelLine.Auto,
)

/** The line under a model of `maker`'s, or null for one Orbit doesn't know. */
@Composable
internal fun modelLine(maker: Maker, model: String): String? {
    val line = MODEL_LINES[model].takeIf { maker.recommended.any { it.id == model } } ?: return null

    return stringResource(
        when (line) {
            ModelLine.Recommended -> R.string.assistant_model_recommended
            ModelLine.MostCapable -> R.string.assistant_model_most_capable
            ModelLine.Balanced -> R.string.assistant_model_balanced
            ModelLine.Fast -> R.string.assistant_model_fast
            ModelLine.Faster -> R.string.assistant_model_faster
            ModelLine.Fastest -> R.string.assistant_model_fastest
            ModelLine.Earlier -> R.string.assistant_model_earlier
            ModelLine.Auto -> R.string.assistant_model_auto
        },
    )
}

/** A maker as the list of makers names it: its product's name, the maker's own words, or "Another, OpenAI-compatible". */
@Composable
internal fun makerTitle(maker: Maker): String = if (maker.customAddress) stringResource(R.string.assistant_maker_compatible) else maker.product

/** One line on a maker: who makes it, and where its key comes from. */
@Composable
internal fun makerLine(maker: Maker): String = stringResource(
    when (maker.id) {
        Makers.anthropic.id -> R.string.assistant_maker_anthropic
        Makers.openAi.id -> R.string.assistant_maker_openai
        Makers.gemini.id -> R.string.assistant_maker_gemini
        Makers.xAi.id -> R.string.assistant_maker_xai
        Makers.mistral.id -> R.string.assistant_maker_mistral
        Makers.deepSeek.id -> R.string.assistant_maker_deepseek
        Makers.kimi.id -> R.string.assistant_maker_kimi
        Makers.openRouter.id -> R.string.assistant_maker_openrouter
        else -> R.string.assistant_maker_compatible_line
    },
)

/** How a plan that includes API credits is used through a key, for the makers whose plans do; null for the others. */
@get:StringRes
internal val IncludedCredits.line: Int?
    get() = when (this) {
        IncludedCredits.None -> null
        IncludedCredits.ClaudeMaxUltraTeam -> R.string.assistant_credits_claude
        IncludedCredits.GoogleAiProUltra -> R.string.assistant_credits_google
        IncludedCredits.MistralPlans -> R.string.assistant_credits_mistral
    }

/** Who a connection talks to, under its name: its maker (and who makes it), or an OpenAI-compatible server's host. */
@Composable
internal fun connectionMaker(connection: Connection): String {
    val maker = connection.maker

    return when {
        maker == null -> connection.makerId
        maker.customAddress -> hostOf(connection.baseUrl)
        maker.product == maker.company -> maker.product
        else -> stringResource(R.string.assistant_product_by_company, maker.product, maker.company)
    }
}

/** An address's host, for an OpenAI-compatible server's name in sentences: `api.groq.com`. */
internal fun hostOf(address: String): String = address.toHttpUrlOrNull()?.host ?: address

/** Who answered, as the sentences about what went wrong name it: `maker`'s product, or for an OpenAI-compatible server, the host of `address`. */
internal fun whoAnswered(maker: Maker, address: String): String = if (maker.customAddress) hostOf(address) else maker.product

/**
 * What went wrong, in a sentence that says how to put it right. `maker`
 * names who answered (for an OpenAI-compatible server, the host of
 * `address`), and `address` is what was typed, so a plain `http://`
 * address hears why it's refused.
 */
@Composable
internal fun problemText(error: AssistantError, maker: Maker, address: String): String {
    val who = whoAnswered(maker, address)

    return when (error) {
        is AssistantError.KeyRefused -> stringResource(R.string.assistant_error_key_refused, who)
        is AssistantError.WorkspaceNeeded -> stringResource(R.string.assistant_error_workspace_needed)
        is AssistantError.OutOfCredits -> stringResource(R.string.assistant_error_out_of_credits, who)
        is AssistantError.RateLimited -> stringResource(R.string.assistant_error_rate_limited)
        is AssistantError.Busy -> stringResource(R.string.assistant_error_busy, who)
        is AssistantError.ModelNotFound -> stringResource(R.string.assistant_error_model_not_found, who, error.model)
        is AssistantError.Refused -> stringResource(R.string.assistant_error_refused, who)
        AssistantError.TooLarge -> stringResource(R.string.assistant_error_too_large, who)
        AssistantError.ContextFull -> stringResource(R.string.assistant_context_full, who)
        is AssistantError.ServerError -> stringResource(R.string.assistant_error_server, who, error.status)
        AssistantError.NoConnection -> stringResource(R.string.assistant_error_no_connection)
        AssistantError.ConnectionLost -> stringResource(R.string.assistant_error_connection_lost)
        AssistantError.NotTheApi -> stringResource(if (maker.customAddress) R.string.assistant_error_not_compatible else R.string.assistant_error_not_the_api, who)
        AssistantError.AnswerTooLarge -> stringResource(R.string.assistant_error_answer_too_large, who)
        AssistantError.Untrusted -> stringResource(R.string.assistant_error_untrusted)
        is AssistantError.Redirected -> error.host?.let { stringResource(R.string.assistant_error_redirected, it) } ?: stringResource(R.string.assistant_error_redirected_elsewhere)
        AssistantError.NotHttps -> stringResource(if (address.trim().startsWith("http://", ignoreCase = true)) R.string.assistant_error_plain_http else R.string.assistant_error_not_https)
        AssistantError.NoModelList -> stringResource(R.string.assistant_type_a_model)
        AssistantError.LooksLikeAKey -> stringResource(R.string.assistant_error_looks_like_a_key)
        AssistantError.NotAWorkspace -> stringResource(R.string.assistant_error_not_a_workspace)
        AssistantError.KeyMissing -> stringResource(R.string.assistant_error_key_missing)
        AssistantError.KeyGone -> stringResource(R.string.assistant_error_key_gone)
        AssistantError.CantKeepKey -> stringResource(R.string.assistant_error_cant_keep_key)
        AssistantError.CantSaveChange -> stringResource(R.string.assistant_error_cant_save_change)
        AssistantError.KeyLostInMove -> stringResource(R.string.assistant_error_key_lost_in_move)
        AssistantError.CantDisconnect -> stringResource(R.string.assistant_error_cant_disconnect)
        AssistantError.NoModel -> stringResource(R.string.assistant_error_no_model, who)
        AssistantError.PhoneLocked -> stringResource(R.string.assistant_error_locked)
        AssistantError.KeyForAnotherAddress, AssistantError.NotConnected, AssistantError.PrivateMapsOff, AssistantError.Unexpected -> stringResource(R.string.assistant_error_unexpected)
    }
}

/** The maker's own words about what went wrong, masked of any key, when it said any. */
internal val AssistantError.makersWords: String?
    get() = when (this) {
        is AssistantError.KeyRefused -> message
        is AssistantError.WorkspaceNeeded -> message
        is AssistantError.OutOfCredits -> message
        is AssistantError.Refused -> message
        else -> null
    }?.takeIf { it.isNotBlank() }
