package com.devbao.folioagent.todo

import org.json.JSONObject

/**
 * 待办插件的全部声明。这里的工具 ID 与 [TodoPluginApplication] 的 handler 表、能力引用必须一致。
 *
 * Schema 只使用 Host 校验器支持的子集：type、properties、required、additionalProperties、
 * items、enum、const 和四个注解关键字。长度、范围这类业务约束在 handler 里判断。
 */
internal object TodoCatalog {
    const val CREATE = "todo.create"
    const val LIST = "todo.list"
    const val GET = "todo.get"
    const val UPDATE = "todo.update"
    const val COMPLETE = "todo.complete"
    const val REOPEN = "todo.reopen"
    const val DELETE = "todo.delete"
    const val TODAY = "todo.today"

    val todoOutput: JSONObject = JSONObject(
        """
        {"type":"object","required":["id","title","status"],"properties":{
          "id":{"type":"integer","description":"待办编号。"},
          "title":{"type":"string"},
          "status":{"type":"string","enum":["pending","completed"]},
          "notes":{"type":"string"},
          "plannedOn":{"type":"string","description":"计划日期，YYYY-MM-DD。"},
          "priority":{"type":"string","enum":["low","normal","high"]},
          "createdAt":{"type":"string","description":"创建时间，带时区偏移的 ISO 8601。"},
          "completedAt":{"type":"string","description":"完成时间，带时区偏移的 ISO 8601。"}}}
        """.trimIndent(),
    )

    val createInput: JSONObject = JSONObject(
        """
        {"type":"object","required":["title"],"properties":{
          "title":{"type":"string","description":"待办标题，1 到 200 个字符。"},
          "notes":{"type":"string","description":"补充说明，最多 2000 个字符。"},
          "plannedOn":{"type":"string","description":"计划执行的本地日期，格式 YYYY-MM-DD；省略表示暂不安排日期。"},
          "priority":{"type":"string","enum":["low","normal","high"],"default":"normal","description":"优先级，默认 normal。"}},
         "additionalProperties":false}
        """.trimIndent(),
    )

    val listInput: JSONObject = JSONObject(
        """
        {"type":"object","properties":{
          "status":{"type":"string","enum":["all","pending","completed"],"default":"all","description":"筛选状态，默认 all。"},
          "plannedOn":{"type":"string","description":"只返回计划日为该日期的待办，格式 YYYY-MM-DD。"},
          "query":{"type":"string","description":"在标题和说明中做包含匹配的关键词。"},
          "limit":{"type":"integer","description":"返回条数上限，1 到 100，默认 20。"}},
         "additionalProperties":false}
        """.trimIndent(),
    )

    val listOutput: JSONObject = JSONObject(
        """
        {"type":"object","required":["todos","total"],"properties":{
          "todos":{"type":"array","items":{}},
          "total":{"type":"integer","description":"符合筛选条件的事项总数，可能大于返回条数。"}}}
        """.trimIndent(),
    ).apply {
        getJSONObject("properties").getJSONObject("todos").put("items", todoOutput)
    }

    val idInput: JSONObject = JSONObject(
        """
        {"type":"object","required":["id"],"properties":{
          "id":{"type":"integer","description":"待办编号。"}},
         "additionalProperties":false}
        """.trimIndent(),
    )

    val updateInput: JSONObject = JSONObject(
        """
        {"type":"object","required":["id"],"properties":{
          "id":{"type":"integer","description":"待办编号。"},
          "title":{"type":"string","description":"新的标题，1 到 200 个字符。"},
          "notes":{"type":"string","description":"新的说明；传空字符串表示清空。"},
          "plannedOn":{"type":"string","description":"新的计划日期，格式 YYYY-MM-DD；传空字符串表示清空日期。"},
          "priority":{"type":"string","enum":["low","normal","high"],"description":"新的优先级。"}},
         "additionalProperties":false}
        """.trimIndent(),
    )

    val deleteOutput: JSONObject = JSONObject(
        """
        {"type":"object","required":["id","deleted"],"properties":{
          "id":{"type":"integer"},
          "deleted":{"type":"boolean","description":"恒为 true，删除失败时返回错误。"}}}
        """.trimIndent(),
    )

    /** 今日汇总的输入固定为访问时间和设备时区，required 必须恰好是这两个字段。 */
    val todayInput: JSONObject = JSONObject(
        """
        {"type":"object","required":["enteredAt","timeZone"],"properties":{
          "enteredAt":{"type":"string","description":"进入今日页的时间，带偏移的 ISO 8601。"},
          "timeZone":{"type":"string","description":"设备时区 ID，如 Asia/Shanghai。"}},
         "additionalProperties":false}
        """.trimIndent(),
    )

    val todayOutput: JSONObject = JSONObject(
        """{"type":"object","required":["completed","due","overdue"],"properties":{}}""",
    ).apply {
        val properties = getJSONObject("properties")
        listOf("completed", "due", "overdue").forEach { name ->
            properties.put(name, JSONObject().put("type", "array").put("items", todoOutput))
        }
    }

    private val tasks = listOf("tasks")
    private val keywords = listOf("待办", "任务", "todo", "task", "提醒")

    private val tools = listOf(
        ToolDeclaration(
            id = CREATE,
            name = "新建待办",
            description = "新建一条待办并返回编号。标题必填，可指定计划日期（YYYY-MM-DD）与优先级。",
            sideEffect = SideEffect.WRITE,
            inputSchema = createInput,
            outputSchema = todoOutput,
            requiresApproval = true,
            categoryIds = tasks,
            keywords = keywords,
            examples = listOf(
                ToolExample("记一下明天下午给客户回电话", JSONObject("""{"title":"给客户回电话","plannedOn":"2026-12-12"}""")),
                ToolExample("加一条高优先级待办：周五前交季度报告"),
            ),
        ),
        ToolDeclaration(
            id = LIST,
            name = "查询待办",
            description = "按状态、计划日期或关键词筛选待办，未完成优先、计划日升序排列，返回条目和命中总数。",
            sideEffect = SideEffect.READ_ONLY,
            inputSchema = listInput,
            outputSchema = listOutput,
            categoryIds = tasks,
            keywords = keywords,
            examples = listOf(
                ToolExample("这周还有哪些待办没做完"),
                ToolExample("列出今天到期的待办", JSONObject("""{"status":"pending","plannedOn":"2026-12-11"}""")),
            ),
        ),
        ToolDeclaration(
            id = GET,
            name = "查看待办",
            description = "按编号读取一条待办的完整字段。",
            sideEffect = SideEffect.READ_ONLY,
            inputSchema = idInput,
            outputSchema = todoOutput,
            categoryIds = tasks,
            keywords = keywords,
        ),
        ToolDeclaration(
            id = UPDATE,
            name = "修改待办",
            description = "按编号修改待办的标题、说明、计划日期或优先级，只传需要变更的字段。",
            sideEffect = SideEffect.WRITE,
            inputSchema = updateInput,
            outputSchema = todoOutput,
            requiresApproval = true,
            categoryIds = tasks,
            keywords = keywords,
        ),
        ToolDeclaration(
            id = COMPLETE,
            name = "完成待办",
            description = "按编号把待办标记为已完成，重复调用不会改变首次完成时间。",
            sideEffect = SideEffect.WRITE,
            inputSchema = idInput,
            outputSchema = todoOutput,
            requiresApproval = true,
            categoryIds = tasks,
            keywords = keywords,
        ),
        ToolDeclaration(
            id = REOPEN,
            name = "重开待办",
            description = "按编号把已完成的待办恢复为未完成。",
            sideEffect = SideEffect.WRITE,
            inputSchema = idInput,
            outputSchema = todoOutput,
            requiresApproval = true,
            categoryIds = tasks,
            keywords = keywords,
        ),
        ToolDeclaration(
            id = DELETE,
            name = "删除待办",
            description = "按编号永久删除一条待办，删除后无法恢复。",
            sideEffect = SideEffect.WRITE,
            inputSchema = idInput,
            outputSchema = deleteOutput,
            requiresApproval = true,
            categoryIds = tasks,
            keywords = keywords,
        ),
    )

    private val capabilities = listOf(
        CapabilityDeclaration(
            id = "todo.manage",
            name = "待办管理",
            description = "创建、查询、修改、完成、重开或删除待办事项，可按状态、计划日期和关键词筛选。",
            examples = listOf(
                "记一下明天下午三点给客户回电话",
                "这周还有哪些待办没做完",
                "把买菜那条待办标记完成",
                "把上周那条待办删掉",
            ),
            instructions = listOf(
                "用户要求记录一件事时使用 {{tool:todo.create}}。相对日期先按当前日期换算成 YYYY-MM-DD 再传给 plannedOn；用户没有提到日期时省略该参数。",
                "用户想查看、回忆或确认待办时使用 {{tool:todo.list}}，按状态、计划日期或关键词筛选；需要某一条的完整字段时用 {{tool:todo.get}}。",
                "修改标题、说明、计划日或优先级用 {{tool:todo.update}}，只传需要变更的字段；清空说明或计划日时传空字符串。",
                "标记完成用 {{tool:todo.complete}}，撤销完成用 {{tool:todo.reopen}}，删除用 {{tool:todo.delete}}，删除前先向用户确认。",
                "编号未知时先用 {{tool:todo.list}} 找出候选条目；仍无法确定唯一目标时，把候选编号和标题告诉用户并请其选择，不要猜。",
                "工具返回成功后只复述返回值里的字段（编号、标题、计划日、状态），不要编造未返回的内容。",
            ),
            toolIds = listOf(CREATE, LIST, GET, UPDATE, COMPLETE, REOPEN, DELETE),
        ),
    )

    private val dailySummary = DailySummaryTool(
        id = TODAY,
        name = "今日待办",
        description = "读取进入今日页时与当天有关的待办：今天完成的、今天到期的、以及已经逾期的未完成事项。",
        resultDescription = "completed 为访问当天（按 timeZone 的自然日）从零点截至 enteredAt 已完成的待办；due 为计划日就是当天且截至 enteredAt 尚未完成的待办；overdue 为计划日早于当天且仍未完成的待办。每项含 id、title、status，有计划和优先级的还会带 plannedOn 与 priority。空数组表示当天没有该类事项。",
        inputSchema = todayInput,
        outputSchema = todayOutput,
    )

    fun build(pluginId: String): PluginCatalogModel = PluginCatalogModel(
        info = PluginInfo(pluginId = pluginId, name = "待办插件"),
        tools = tools,
        capabilities = capabilities,
        dailySummary = dailySummary,
    )
}
