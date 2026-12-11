package com.devbao.folioagent.todo

/**
 * 参数本身不成立：缺字段、类型不对、为空、超出长度、编号不存在。
 * [ToolDispatcher] 把它映射成 INVALID_ARGUMENT，表示这次调用没有产生任何写入。
 */
internal class InvalidInputException(message: String) : IllegalArgumentException(message)

/**
 * 请求无法按当前状态完成，例如回放的记录已经损坏。
 * [ToolDispatcher] 把它映射成 CONFLICT，由调用方决定是否换参数重试。
 */
internal class TodoConflictException(message: String) : IllegalStateException(message)
