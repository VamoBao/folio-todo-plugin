package com.devbao.folioagent.todo

import org.json.JSONArray
import org.json.JSONObject

/** `getPluginInfoJson()` 的内容。pluginId 必须等于插件的 applicationId。 */
internal data class PluginInfo(
    val pluginId: String,
    val name: String,
    val protocolVersion: Int = 1,
    // 1 表示发布能力目录。不发布时省略字段，显式写 0 会让 Host 拒绝整包导入。
    val capabilityCatalogVersion: Int? = 1,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("pluginId", pluginId)
        .put("name", name)
        .put("protocolVersion", protocolVersion)
        .apply { capabilityCatalogVersion?.let { put("capabilityCatalogVersion", it) } }
}

internal enum class SideEffect(val wire: String) {
    READ_ONLY("read_only"),
    WRITE("write"),
}

internal data class ToolExample(val utterance: String, val arguments: JSONObject? = null) {
    /** 没有参数时发字符串形式，Host 两种都接受。 */
    fun toJson(): Any = if (arguments == null) utterance
    else JSONObject().put("utterance", utterance).put("arguments", arguments)
}

/** 一个工具的完整声明。元数据与 Schema 分两个查询返回，这里放在一起维护。 */
internal data class ToolDeclaration(
    val id: String,
    val name: String,
    val description: String,
    val sideEffect: SideEffect,
    val inputSchema: JSONObject,
    val outputSchema: JSONObject? = null,
    val requiresApproval: Boolean = false,
    val categoryIds: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val examples: List<ToolExample> = emptyList(),
) {
    /** `listToolsJson()` 数组中的一项。可选字段为空时整体省略，不放空数组或 null。 */
    fun metadataJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("description", description)
        .put("sideEffect", sideEffect.wire)
        .put("requiresApproval", requiresApproval)
        .apply {
            if (categoryIds.isNotEmpty()) put("categoryIds", JSONArray(categoryIds))
            if (keywords.isNotEmpty()) put("keywords", JSONArray(keywords))
            if (examples.isNotEmpty()) put("examples", JSONArray().apply { examples.forEach { put(it.toJson()) } })
        }

    /** `getToolSchemaJson(id)` 的返回内容。 */
    fun schemaJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("inputSchema", inputSchema)
        .put("outputSchema", outputSchema ?: JSONObject.NULL)
}

/** `listCapabilitiesJson()` 数组中的一项。 */
internal data class CapabilityDeclaration(
    val id: String,
    val name: String,
    val description: String,
    val instructions: List<String>,
    val toolIds: List<String>,
    val examples: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("description", description)
        .put("examples", JSONArray(examples))
        .put("instructions", JSONArray(instructions))
        .put("toolIds", JSONArray(toolIds))
}

/**
 * `getPluginInfoJson()` 里可选的今日汇总工具。元数据写进插件信息，Schema 经
 * `getToolSchemaJson(id)` 查询，不进 `listToolsJson()`。
 */
internal data class DailySummaryTool(
    val id: String,
    val name: String,
    val description: String,
    val resultDescription: String,
    val inputSchema: JSONObject,
    val outputSchema: JSONObject,
) {
    fun metadataJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("description", description)
        .put("sideEffect", "read_only")
        .put("requiresApproval", false)
        .put("resultDescription", resultDescription)

    fun schemaJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("inputSchema", inputSchema)
        .put("outputSchema", outputSchema)
}

/** 把各类声明组装成四个目录查询的返回值。 */
internal class PluginCatalogModel(
    val info: PluginInfo,
    val tools: List<ToolDeclaration>,
    val capabilities: List<CapabilityDeclaration>,
    val dailySummary: DailySummaryTool? = null,
) {
    init {
        // ID 冲突会让 Host 拒绝整包导入，在编写时就拦住。
        require(dailySummary == null || tools.none { it.id == dailySummary.id }) { "Duplicate local tool ID" }
    }

    fun getPluginInfoJson(): String = info.toJson().apply {
        dailySummary?.let { put("dailySummaryTool", it.metadataJson()) }
    }.toString()

    fun listToolsJson(): String =
        JSONArray().apply { tools.forEach { put(it.metadataJson()) } }.toString()

    /** 普通工具和今日汇总工具共用这一个查询。 */
    fun getToolSchemaJson(localToolId: String): String = (
        tools.firstOrNull { it.id == localToolId }?.schemaJson()
            ?: dailySummary?.takeIf { it.id == localToolId }?.schemaJson()
            ?: throw IllegalArgumentException("Unknown tool")
        ).toString()

    fun listCapabilitiesJson(): String =
        JSONArray().apply { capabilities.forEach { put(it.toJson()) } }.toString()
}
