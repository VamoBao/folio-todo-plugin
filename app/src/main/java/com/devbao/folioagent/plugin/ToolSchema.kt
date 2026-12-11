package com.devbao.folioagent.plugin

import org.json.JSONArray
import org.json.JSONObject

/** The local V2 checks used by both the Host and the example plugin. */
internal object ToolSchema {
    private val keywords = setOf(
        "type", "properties", "required", "additionalProperties", "items", "enum", "const",
        "description", "title", "default", "examples",
    )

    fun matches(value: JSONObject, schema: JSONObject): Boolean =
        runCatching { valid(value, schema, 0) }.getOrDefault(false)

    fun supports(schema: JSONObject): Boolean = runCatching { supports(schema, 0) }.getOrDefault(false)

    private fun supports(schema: JSONObject, depth: Int): Boolean {
        if (depth >= ToolExecutionProtocol.MAX_DEPTH || schema.keys().asSequence().any { it !in keywords }) return false
        val properties = if (schema.has("properties")) schema.getJSONObject("properties") else JSONObject()
        val required = if (schema.has("required")) schema.getJSONArray("required") else JSONArray()
        val types = setOf("object", "array", "string", "boolean", "number", "integer", "null")
        val type = schema.opt("type")
        return (type == null || type is String && type in types || type is JSONArray && type.length() > 0 &&
            type.values().all { it is String && it in types }) &&
            (!schema.has("enum") || schema.getJSONArray("enum").length() > 0) &&
            required.values().all { it is String } &&
            properties.keys().asSequence().all { supportsRule(properties.get(it), depth + 1) } &&
            listOf("items", "additionalProperties").all { key ->
                !schema.has(key) || supportsRule(schema.get(key), depth + 1)
            }
    }

    private fun supportsRule(rule: Any, depth: Int): Boolean =
        rule is Boolean || rule is JSONObject && supports(rule, depth)

    private fun valid(value: Any, schema: JSONObject, depth: Int): Boolean {
        if (depth >= ToolExecutionProtocol.MAX_DEPTH || schema.keys().asSequence().any { it !in keywords }) return false
        if (schema.has("type") && !hasType(value, schema.get("type"))) return false
        if (schema.has("enum") && schema.getJSONArray("enum").values().none { equal(value, it) }) return false
        if (schema.has("const") && !equal(value, schema.get("const"))) return false

        if (value is JSONObject) {
            val properties = if (schema.has("properties")) schema.getJSONObject("properties") else JSONObject()
            val required = if (schema.has("required")) schema.getJSONArray("required") else JSONArray()
            if (required.values().any { !value.has(it as String) }) return false
            return value.keys().asSequence().all { key ->
                val rule = when {
                    properties.has(key) -> properties.get(key)
                    schema.has("additionalProperties") -> schema.get("additionalProperties")
                    else -> true
                }
                validRule(value.get(key), rule, depth + 1)
            }
        }
        if (value is JSONArray && schema.has("items")) {
            val rule = schema.get("items")
            return value.values().all { validRule(it, rule, depth + 1) }
        }
        return true
    }

    private fun validRule(value: Any, rule: Any, depth: Int): Boolean = when (rule) {
        is JSONObject -> valid(value, rule, depth)
        is Boolean -> rule
        else -> false
    }

    private fun hasType(value: Any, type: Any): Boolean = when (type) {
        is JSONArray -> type.values().any { it is String && hasType(value, it) }
        "object" -> value is JSONObject
        "array" -> value is JSONArray
        "string" -> value is String
        "boolean" -> value is Boolean
        "number" -> value is Number
        "integer" -> value is Number && value.toString().toBigDecimal().stripTrailingZeros().scale() <= 0
        "null" -> value === JSONObject.NULL
        else -> false
    }

    private fun equal(left: Any, right: Any): Boolean = when {
        left is Number && right is Number ->
            left.toString().toBigDecimal().compareTo(right.toString().toBigDecimal()) == 0
        left is JSONObject && right is JSONObject ->
            left.length() == right.length() && left.keys().asSequence().all { right.has(it) && equal(left.get(it), right.get(it)) }
        left is JSONArray && right is JSONArray ->
            left.length() == right.length() && left.values().withIndex().all { (index, value) -> equal(value, right.get(index)) }
        else -> left == right
    }

    private fun JSONArray.values() = (0 until length()).asSequence().map(::get)
}
