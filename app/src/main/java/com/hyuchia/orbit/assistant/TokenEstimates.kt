package com.hyuchia.orbit.assistant

/** About how many characters make a token, in the text, JSON and schemas a request carries. */
private const val CHARACTERS_A_TOKEN = 4

/** About how many tokens a picture or a PDF takes, sized as Orbit sends them. */
private const val TOKENS_A_FILE = 1_000L

/**
 * About how many tokens `request` took, with `received` characters of its
 * answer come back (its words, reasoning and calls), for a request stopped
 * before its maker said what it used: Kimi says so only at the stream's
 * end, though it charges for the thinking before it. Each request sends the
 * whole conversation, so it's counted whole: the system prompt, the tools,
 * every message, and each picture or PDF at about [TOKENS_A_FILE]. What its
 * maker `counted` as it began (Claude's input, the cache's included) is
 * taken as it is, and only what came back is estimated. Marked
 * [Usage.estimated], so the panel says "about".
 */
internal fun estimatedUsage(request: TurnRequest, received: Long, counted: Usage? = null): Usage {
    if (counted != null) {
        return counted.copy(output = maxOf(counted.output, received / CHARACTERS_A_TOKEN), estimated = true)
    }

    var characters = request.system.length.toLong()
    var files = 0L

    request.tools.forEach { tool -> characters += tool.name.length + tool.description.length + tool.inputSchema.toString().length }

    fun attached(attachments: List<Attachment>) {
        attachments.forEach { file ->
            if (file.isText) {
                characters += file.bytes.size
            } else {
                files += 1
            }
        }
    }

    request.messages.forEach { message ->
        when (message) {
            is ChatMessage.User -> {
                characters += message.text.length
                attached(message.attachments)
            }

            // The maker's own record goes back whole, its reasoning with it, in place of the words and calls it holds.
            is ChatMessage.Assistant -> characters += message.kept?.raw?.toString()?.length ?: (message.text.length + message.toolCalls.sumOf { it.name.length + it.arguments.length })
            is ChatMessage.ToolResults -> message.results.forEach { result ->
                characters += result.name.length + result.text.length
                attached(result.attachments)
            }
        }
    }

    return Usage(input = characters / CHARACTERS_A_TOKEN + files * TOKENS_A_FILE, output = received / CHARACTERS_A_TOKEN, estimated = true)
}
