package com.devbao.folioagent.todo

import com.devbao.folioagent.plugin.ToolExecutionProtocol.Request
import com.devbao.folioagent.plugin.ToolExecutionProtocol.Result
import org.json.JSONObject
import java.time.Instant

/**
 * 把 [TodoCatalog] 的声明和 [TodoStore] 接起来。
 *
 * Handler 只在 [ToolDispatcher] 校验过入参之后执行，所以这里只处理 Schema 表达不了的业务规则。
 * 抛出的 [InvalidInputException] / [TodoConflictException] 会被映射成 INVALID_ARGUMENT / CONFLICT。
 */
internal object TodoHandlers {
    fun handlers(store: TodoStore): Map<String, ToolDispatcher.Handler> = mapOf(
        TodoCatalog.CREATE to write(TodoCatalog.createInput, TodoCatalog.todoOutput) { request ->
            store.create(request.arguments, Instant.now(), request.requestId)
        },
        TodoCatalog.LIST to read(TodoCatalog.listInput, TodoCatalog.listOutput) { request ->
            store.list(request.arguments)
        },
        TodoCatalog.GET to read(TodoCatalog.idInput, TodoCatalog.todoOutput) { request ->
            store.get(TodoArgs.readId(request.arguments))
        },
        TodoCatalog.UPDATE to write(TodoCatalog.updateInput, TodoCatalog.todoOutput) { request ->
            store.update(
                input = request.arguments,
                id = TodoArgs.readId(request.arguments),
                now = Instant.now(),
                key = request.requestId,
            )
        },
        TodoCatalog.COMPLETE to write(TodoCatalog.idInput, TodoCatalog.todoOutput) { request ->
            store.setCompleted(
                id = TodoArgs.readId(request.arguments),
                completed = true,
                now = Instant.now(),
                key = request.requestId,
            )
        },
        TodoCatalog.REOPEN to write(TodoCatalog.idInput, TodoCatalog.todoOutput) { request ->
            store.setCompleted(
                id = TodoArgs.readId(request.arguments),
                completed = false,
                now = Instant.now(),
                key = request.requestId,
            )
        },
        TodoCatalog.DELETE to write(TodoCatalog.idInput, TodoCatalog.deleteOutput) { request ->
            store.delete(
                id = TodoArgs.readId(request.arguments),
                now = Instant.now(),
                key = request.requestId,
            )
        },
        TodoCatalog.TODAY to read(TodoCatalog.todayInput, TodoCatalog.todayOutput) { request ->
            store.today(
                enteredAt = TodoArgs.instant(TodoArgs.requiredText(request.arguments, "enteredAt")),
                zone = TodoArgs.zone(TodoArgs.requiredText(request.arguments, "timeZone")),
            )
        },
    )

    private fun write(
        input: JSONObject,
        output: JSONObject,
        block: (Request) -> JSONObject,
    ) = ToolDispatcher.Handler(input, output, writes = true) { Result.Success(block(it)) }

    private fun read(
        input: JSONObject,
        output: JSONObject,
        block: (Request) -> JSONObject,
    ) = ToolDispatcher.Handler(input, output, writes = false) { Result.Success(block(it)) }
}
