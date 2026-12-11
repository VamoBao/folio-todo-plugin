package com.devbao.folioagent.plugin

import java.util.UUID
import org.json.JSONObject
import org.json.JSONTokener

internal object ToolExecutionProtocol {
    const val ACCEPTED = 0
    const val INVALID_REQUEST = 1
    const val BUSY = 2
    const val CONFLICT = 3
    const val TIMEOUT_MS = 30_000L
    const val REQUEST_BYTES = 64 * 1024
    const val RESPONSE_BYTES = 128 * 1024
    const val MAX_DEPTH = 48

    data class Request(val requestId: String, val toolId: String, val arguments: JSONObject) {
        fun toJson() = JSONObject().put("requestId", requestId).put("toolId", toolId).put("arguments", arguments)
    }

    sealed interface Result {
        data class Success(val data: JSONObject) : Result
        data class Failure(val code: String, val message: String) : Result
    }

    data class Response(val requestId: String, val result: Result) {
        fun toJson(): JSONObject {
            val json = JSONObject().put("requestId", requestId)
            return when (result) {
                is Result.Success -> json.put("success", true).put("data", result.data).put("error", JSONObject.NULL)
                is Result.Failure -> json.put("success", false).put("data", JSONObject.NULL)
                    .put("error", JSONObject().put("code", result.code).put("message", result.message))
            }
        }
    }

    fun request(raw: String): Request {
        val json = parseObject(raw, REQUEST_BYTES)
        val id = json.get("requestId") as String
        val toolId = json.get("toolId") as String
        require(isRequestId(id) && toolId.isNotBlank())
        return Request(id, toolId, json.getJSONObject("arguments"))
    }

    fun response(raw: String): Response {
        val json = parseObject(raw, RESPONSE_BYTES)
        val id = json.get("requestId") as String
        require(isRequestId(id))
        val result = when (json.get("success") as Boolean) {
            true -> {
                require(json.get("error") === JSONObject.NULL)
                Result.Success(json.getJSONObject("data"))
            }
            false -> {
                require(json.get("data") === JSONObject.NULL)
                val error = json.getJSONObject("error")
                val code = error.get("code") as String
                val message = error.get("message") as String
                require(code.matches(errorCode) && message.isNotBlank())
                Result.Failure(code, message)
            }
        }
        return Response(id, result)
    }

    fun isRequestId(id: String): Boolean =
        id.length == 36 && runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    fun fits(raw: String, limit: Int) = raw.length <= limit && raw.toByteArray(Charsets.UTF_8).size <= limit

    private val errorCode = Regex("[A-Z][A-Z0-9_]{0,63}")

    private fun parseObject(raw: String, limit: Int): JSONObject {
        require(fits(raw, limit))
        var depth = 0
        var quote: Char? = null
        var escaped = false
        for (char in raw) {
            when {
                escaped -> escaped = false
                quote != null -> when (char) {
                    '\\' -> escaped = true
                    quote -> quote = null
                }
                char == '"' || char == '\'' -> quote = char
                char == '{' || char == '[' -> require(++depth <= MAX_DEPTH)
                char == '}' || char == ']' -> require(--depth >= 0)
            }
        }
        require(depth == 0 && quote == null)
        val reader = JSONTokener(raw)
        val value = reader.nextValue() as JSONObject
        require(reader.nextClean() == '\u0000')
        return value
    }
}
