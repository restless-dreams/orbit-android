package com.hyuchia.orbit.assistant

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Keywords whose value is a map of names to schemas: the names are anyone's, never keywords. */
private val NAMED_SCHEMAS = setOf("properties", "\$defs", "definitions", "patternProperties")

/** Keywords whose value is one schema. */
private val ONE_SCHEMA = setOf("items", "additionalProperties", "not", "contains", "if", "then", "else", "propertyNames")

/** Keywords whose value is a list of schemas. */
private val SCHEMA_LISTS = setOf("anyOf", "oneOf", "allOf", "prefixItems")

/** What Moonshot's MFJS doesn't have. */
private val NOT_IN_MOONSHOT = setOf("title", "\$comment", "format", "exclusiveMinimum", "exclusiveMaximum", "prefixItems")

/** What Gemini's `parametersJsonSchema` takes (its documented subset); `const` and `oneOf` are rewritten into it. */
private val IN_GEMINI = setOf(
    "type", "title", "description", "properties", "required", "additionalProperties", "enum", "format",
    "minimum", "maximum", "items", "prefixItems", "minItems", "maxItems", "anyOf", "\$ref", "\$defs",
)

/** Tool schemas as each maker takes them, from the JSON Schema a tool declares. */
internal object Schemas {
    fun forDialect(schema: JsonObject, dialect: SchemaDialect): JsonObject = when (dialect) {
        SchemaDialect.Full -> schema
        SchemaDialect.Moonshot -> clean(schema) { keyword, value -> if (keyword in NOT_IN_MOONSHOT) null else keyword to value }
        SchemaDialect.Gemini -> clean(schema, ::gemini)
    }

    private fun gemini(keyword: String, value: JsonElement): Pair<String, JsonElement>? = when (keyword) {
        "const" -> "enum" to JsonArray(listOf(value))
        "oneOf" -> "anyOf" to value
        in IN_GEMINI -> keyword to value
        else -> null
    }

    /** `schema` with each keyword, at every depth, as `keep` has it (null drops it); names in `properties` are left alone. */
    private fun clean(schema: JsonObject, keep: (String, JsonElement) -> Pair<String, JsonElement>?): JsonObject {
        fun walk(element: JsonElement): JsonElement {
            val fields = element as? JsonObject ?: return element

            return JsonObject(
                fields.entries.mapNotNull { (keyword, value) ->
                    val (name, kept) = keep(keyword, value) ?: return@mapNotNull null

                    name to when {
                        name in NAMED_SCHEMAS && kept is JsonObject -> JsonObject(kept.mapValues { walk(it.value) })
                        name in ONE_SCHEMA -> walk(kept)
                        name in SCHEMA_LISTS && kept is JsonArray -> JsonArray(kept.map(::walk))
                        else -> kept
                    }
                }.toMap(),
            )
        }

        return walk(schema) as JsonObject
    }
}
