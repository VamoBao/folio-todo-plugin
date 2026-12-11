package com.devbao.folioagent.todo

import com.devbao.folioagent.plugin.ToolExecutionProtocol as Protocol
import com.devbao.folioagent.plugin.ToolExecutionProtocol.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 执行器的关键行为：同一 requestId 只执行一次、载荷不同要报冲突、取消要回执 OUTCOME_UNKNOWN。
 * 跨进程重启后的去重由 TodoStore 的 requests 表负责，这里只测内存层。
 */
class ToolDispatcherTest {

    private val requestId = "2f1c9a5e-6b1e-4c5e-9d0a-1b2c3d4e5f60"
    private val schema = JSONObject("""{"type":"object","properties":{"value":{"type":"string"}}}""")

    private fun payload(arguments: String) =
        """{"requestId":"$requestId","toolId":"test.echo","arguments":$arguments}"""

    private fun handler(
        writes: Boolean = false,
        execute: suspend (Protocol.Request) -> Result,
    ) = mapOf("test.echo" to ToolDispatcher.Handler(schema, schema, writes, execute))

    @Test
    fun malformedPayloadIsRejectedBeforeExecution() = runBlocking {
        var executions = 0
        val dispatcher = ToolDispatcher(this, { 0L }, handler {
            executions++
            Result.Success(JSONObject())
        })
        assertEquals(Protocol.INVALID_REQUEST, dispatcher.start(1, "{not json", {}))
        assertEquals(0, executions)
    }

    @Test
    fun duplicateRequestRunsOnceAndRepliesToTheLatestCallback() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var executions = 0
        val handlers = handler {
            executions++
            gate.await()
            Result.Success(JSONObject().put("value", "done"))
        }
        val dispatcher = ToolDispatcher(this, { 0L }, handlers)
        val first = CompletableDeferred<String>()
        val second = CompletableDeferred<String>()

        assertEquals(Protocol.ACCEPTED, dispatcher.start(1, payload("{}"), first::complete))
        // 第一次还在执行：第二次调用只替换回调，不会重新执行。
        assertEquals(Protocol.ACCEPTED, dispatcher.start(1, payload("{}"), second::complete))
        gate.complete(Unit)

        val raw = withTimeout(5_000) { second.await() }
        assertTrue(JSONObject(raw).getBoolean("success"))
        assertEquals(1, executions)
        // 被替换掉的回调不再收到结果，避免同一次执行回执两次。
        assertFalse(first.isCompleted)
    }

    @Test
    fun differentPayloadWithSameRequestIdIsConflict() = runBlocking {
        val dispatcher = ToolDispatcher(this, { 0L }, handler { Result.Success(JSONObject()) })
        assertEquals(Protocol.ACCEPTED, dispatcher.start(1, payload("""{"value":"a"}"""), {}))
        assertEquals(Protocol.CONFLICT, dispatcher.start(1, payload("""{"value":"b"}"""), {}))
    }

    @Test
    fun cancelReportsOutcomeUnknown() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val dispatcher = ToolDispatcher(this, { 0L }, handler(writes = true) {
            gate.await()
            Result.Success(JSONObject())
        })
        val response = CompletableDeferred<String>()
        assertEquals(Protocol.ACCEPTED, dispatcher.start(1, payload("{}"), response::complete))

        dispatcher.cancel(1, requestId)
        val json = JSONObject(withTimeout(5_000) { response.await() })
        assertFalse(json.getBoolean("success"))
        assertEquals("OUTCOME_UNKNOWN", json.getJSONObject("error").getString("code"))
    }

    @Test
    fun invalidInputIsReportedAsInvalidArgument() = runBlocking {
        val dispatcher = ToolDispatcher(this, { 0L }, handler {
            throw InvalidInputException("title 需要 1 到 200 个字符")
        })
        val json = JSONObject(dispatcher.invoke("test.echo", "{}"))
        assertFalse(json.getBoolean("success"))
        assertEquals("INVALID_ARGUMENT", json.getJSONObject("error").getString("code"))
    }

    @Test
    fun invokeIsSynchronousAndValidatesTheTool() = runBlocking {
        val dispatcher = ToolDispatcher(this, { 0L }, handler { request ->
            Result.Success(JSONObject().put("value", request.arguments.optString("value")))
        })
        val response = JSONObject(dispatcher.invoke("test.echo", """{"value":"hi"}"""))
        assertTrue(response.getBoolean("success"))
        assertEquals("hi", response.getJSONObject("data").getString("value"))

        val missing = JSONObject(dispatcher.invoke("test.missing", "{}"))
        assertFalse(missing.getBoolean("success"))
        assertEquals("TOOL_NOT_FOUND", missing.getJSONObject("error").getString("code"))

        val invalid = JSONObject(dispatcher.invoke("test.echo", "[]"))
        assertFalse(invalid.getBoolean("success"))
        assertEquals("INVALID_ARGUMENT", invalid.getJSONObject("error").getString("code"))
    }
}
