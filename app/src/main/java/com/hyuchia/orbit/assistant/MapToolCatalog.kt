package com.hyuchia.orbit.assistant

import android.content.res.AssetManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Orbit's tool that flies the map on screen to an idea: offered only for a map on screen. */
const val SHOW_NODE = "show_node"

/**
 * Orbit's map tools as the AI sees them, written beside the pages as
 * they're built (`assets/map/map-tools.json`, `web/map-tool-catalog.ts`), so
 * the app lists them without a page: their [definitions], as a map on screen
 * offers them ([SHOW_NODE] among them), and how to use them, for the AI's
 * system prompt ([instructions]). Read once.
 */
class MapToolCatalog private constructor(val definitions: List<ToolDefinition>, private val instructions: Instructions) {
    /** How to use the tools: on a map on screen, where each change shows as it's made, or on maps read as text; for an AI that only reads them, or changes them too. */
    fun instructions(onScreen: Boolean, readOnly: Boolean): String = when {
        onScreen && readOnly -> instructions.onScreenReadOnly
        onScreen -> instructions.onScreen
        readOnly -> instructions.onTextReadOnly
        else -> instructions.onText
    }

    /** The tool called `name`, if Orbit has one. */
    fun definition(name: String): ToolDefinition? = definitions.firstOrNull { it.name == name }

    @Serializable
    private class Instructions(val onScreen: String, val onScreenReadOnly: String, val onText: String, val onTextReadOnly: String)

    /** Whether a tool only reads, and whether it can remove or overwrite what's there: one that doesn't say is taken for one that changes the map. */
    @Serializable
    private class Annotations(val readOnlyHint: Boolean = false, val destructiveHint: Boolean = false)

    @Serializable
    private class Definition(val name: String, val description: String, val inputSchema: JsonObject, val annotations: Annotations = Annotations())

    @Serializable
    private class Catalog(val instructions: Instructions, val definitions: List<Definition>)

    companion object {
        /** Where the build writes it, among the app's assets. */
        const val ASSET = "map/map-tools.json"

        private val json = Json { ignoreUnknownKeys = true }

        /** The catalog in `text`, as map-tools.json has it. */
        fun read(text: String): MapToolCatalog {
            val catalog = json.decodeFromString(Catalog.serializer(), text)

            val definitions = catalog.definitions.map { definition ->
                ToolDefinition(
                    name = definition.name,
                    description = definition.description,
                    inputSchema = definition.inputSchema,
                    readOnly = definition.annotations.readOnlyHint,
                    destructive = definition.annotations.destructiveHint,
                )
            }

            return MapToolCatalog(definitions, catalog.instructions)
        }

        /** The catalog the build wrote among the app's assets. */
        fun fromAssets(assets: AssetManager): MapToolCatalog = read(assets.open(ASSET).use { it.readBytes().decodeToString() })
    }
}
