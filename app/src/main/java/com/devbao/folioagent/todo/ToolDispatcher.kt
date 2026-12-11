package com.devbao.folioagent.todo

import com.devbao.folioagent.plugin.ToolExecutionProtocol as Protocol
import com.devbao.folioagent.plugin.ToolExecutionProtocol.Request
import com.devbao.folioagent.plugin.ToolExecutionProtocol.Result
import com.devbao.folioagent.plugin.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

internal class ToolDispatcher(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val handlers: Map<String, Handler>,
) {
    data class Handler(
        val input: JSONObject,
        val output: JSONObject,
        val writes: Boolean,
        val execute: suspend (Request) -> Result,
    )

    private data class Key(val uid: Int, val requestId: String)

    private class Entry(val payload: String, var reply: ((String) -> Unit)?) {
        lateinit var job: Job
        var completedAt = 0L
        var response: String? = null
    }

    private val lock = Any()
    private val entries = mutableMapOf<Key, Entry>()

    fun start(uid: Int, payload: String, reply: (String) -> Unit): Int {
        val request = runCatching { Protocol.request(payload) }.getOrNull() ?: return Protocol.INVALID_REQUEST
        val key = Key(uid, request.requestId)
        var replay: String? = null
        var newJob: Job? = null
        synchronized(lock) {
            val now = clock()
            entries.values.removeAll { it.response != null && now - it.completedAt >= Protocol.TIMEOUT_MS }
            val existing = entries[key]
            if (existing != null) {
                if (payload != existing.payload) return Protocol.CONFLICT
                replay = existing.response
                if (replay == null) existing.reply = reply
            } else {
                if (entries.size >= MAX_ENTRIES) return Protocol.BUSY
                val entry = Entry(payload, reply)
                entry.job = scope.launch(start = CoroutineStart.LAZY) {
                    val response = execute(request)
                    val callback = synchronized(lock) {
                        entry.response = response
                        entry.completedAt = clock()
                        entry.reply.also { entry.reply = null }
                    }
                    runCatching { callback?.invoke(response) }
                }
                entry.job.invokeOnCompletion {
                    val delivery = synchronized(lock) {
                        if (entry.response == null && entries[key] === entry) {
                            val cancelled = response(request, Result.Failure("OUTCOME_UNKNOWN", "The tool was cancelled."))
                            entry.response = cancelled
                            entry.completedAt = clock()
                            entry.reply.also { entry.reply = null }?.let { it to cancelled }
                        } else null
                    }
                    delivery?.let { (callback, raw) -> scope.launch { runCatching { callback(raw) } } }
                }
                entries[key] = entry
                newJob = entry.job
            }
        }
        newJob?.start()
        replay?.let { response -> scope.launch { runCatching { reply(response) } } }
        return Protocol.ACCEPTED
    }

    fun cancel(uid: Int, requestId: String) {
        val job = synchronized(lock) { entries[Key(uid, requestId)]?.job }
        job?.cancel()
    }

    /**
     * V1 `invokeTool` 的同步兼容入口，调用方阻塞等待结果。
     *
     * 参数通常是 arguments 对象本身，同时兼容旧版包了一层 `{"arguments": {...}}` 的写法。
     * 这里不复用 [start]：旧接口没有回调，也没有可靠的 requestId 供调用方重试去重。
     */
    suspend fun invoke(toolId: String, argumentsJson: String): String {
        val requestId = UUID.randomUUID().toString()
        if (!Protocol.fits(argumentsJson, Protocol.REQUEST_BYTES)) {
            return failureResponse(requestId, "INVALID_ARGUMENT", "The request exceeded the size limit.")
        }
        val arguments = runCatching {
            val json = JSONObject(argumentsJson)
            json.optJSONObject("arguments") ?: json
        }.getOrElse {
            return failureResponse(requestId, "INVALID_ARGUMENT", "Arguments must be a JSON object.")
        }
        return execute(Protocol.Request(requestId, toolId, arguments))
    }

    private fun failureResponse(requestId: String, code: String, message: String): String =
        Protocol.Response(requestId, Result.Failure(code, message)).toJson().toString()

    private suspend fun execute(request: Request): String {
        val handler = handlers[request.toolId]
            ?: return response(request, Result.Failure("TOOL_NOT_FOUND", "The tool is unavailable."))
        if (!ToolSchema.matches(request.arguments, handler.input)) {
            return response(request, Result.Failure("INVALID_ARGUMENT", "Arguments do not match the tool schema."))
        }
        val result = try {
            handler.execute(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (rejected: InvalidInputException) {
            Result.Failure("INVALID_ARGUMENT", rejected.message ?: "Arguments are invalid.")
        } catch (conflict: TodoConflictException) {
            Result.Failure("CONFLICT", conflict.message ?: "The request conflicts with an earlier one.")
        } catch (_: Exception) {
            failure(handler, "The tool could not complete.")
        }
        if (result is Result.Success && !ToolSchema.matches(result.data, handler.output)) {
            return response(request, failure(handler, "The result did not match the tool schema."))
        }
        val raw = response(request, result)
        return if (Protocol.fits(raw, Protocol.RESPONSE_BYTES)) raw
        else response(request, failure(handler, "The tool result exceeded the size limit."))
    }

    private fun failure(handler: Handler, message: String): Result.Failure =
        Result.Failure(if (handler.writes) "OUTCOME_UNKNOWN" else "EXECUTION_FAILED", message)

    private fun response(request: Request, result: Result) = Protocol.Response(request.requestId, result).toJson().toString()

    private companion object {
        const val MAX_ENTRIES = 128
    }
}
