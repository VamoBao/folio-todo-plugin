package com.devbao.folioagent.todo

import com.devbao.folioagent.plugin.ToolSchema
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 校验声明本身满足 Host 的契约：ID 唯一、Schema 只用了受支持的关键字、能力引用的工具都存在。
 * 这些错误会让 Host 拒绝整个插件包，所以在编译期之外再拦一层。
 */
class TodoCatalogTest {

    private val pluginId = "com.devbao.folioagent.todo"
    private val catalog = TodoCatalog.build(pluginId)

    private fun info(): JSONObject = JSONObject(catalog.getPluginInfoJson())

    private fun tools(): List<JSONObject> =
        JSONArray(catalog.listToolsJson()).let { array -> (0 until array.length()).map(array::getJSONObject) }

    private fun capabilities(): List<JSONObject> =
        JSONArray(catalog.listCapabilitiesJson()).let { array -> (0 until array.length()).map(array::getJSONObject) }

    @Test
    fun pluginInfoEchoesApplicationIdAndProtocol() {
        val json = info()
        assertEquals(pluginId, json.getString("pluginId"))
        assertTrue(json.getString("name").isNotBlank())
        assertEquals(1, json.getInt("protocolVersion"))
        assertEquals(1, json.getInt("capabilityCatalogVersion"))
    }

    @Test
    fun toolIdsAreUniqueAndDeclareSideEffects() {
        val ids = tools().map { it.getString("id") }
        assertEquals(ids.size, ids.toSet().size)
        tools().forEach { tool ->
            assertFalse(tool.getString("id").contains(":"))
            assertTrue(tool.getString("name").isNotBlank())
            assertTrue(tool.getString("description").isNotBlank())
            assertTrue(tool.getString("sideEffect") in setOf("read_only", "write", "device_action"))
        }
    }

    @Test
    fun writeToolsRequireApproval() {
        tools().filter { it.getString("sideEffect") == "write" }.forEach {
            assertTrue("${it.getString("id")} 是写操作，需要审批", it.getBoolean("requiresApproval"))
        }
    }

    @Test
    fun schemasAreSupportedAndEchoTheirId() {
        tools().forEach { tool ->
            val id = tool.getString("id")
            val schema = JSONObject(catalog.getToolSchemaJson(id))
            assertEquals(id, schema.getString("id"))
            val input = schema.getJSONObject("inputSchema")
            assertEquals("object", input.getString("type"))
            assertTrue("$id 的 inputSchema 使用了不支持的关键字", ToolSchema.supports(input))
            assertTrue("$id 的 outputSchema 使用了不支持的关键字", ToolSchema.supports(schema.getJSONObject("outputSchema")))
        }
    }

    @Test
    fun unknownToolSchemaIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { catalog.getToolSchemaJson("todo.missing") }
    }

    @Test
    fun dailySummaryIsDeclaredOutsideToolList() {
        val summary = info().getJSONObject("dailySummaryTool")
        assertEquals(TodoCatalog.TODAY, summary.getString("id"))
        assertEquals("read_only", summary.getString("sideEffect"))
        assertFalse(summary.getBoolean("requiresApproval"))
        assertTrue(summary.getString("resultDescription").isNotBlank())
        assertFalse(tools().any { it.getString("id") == TodoCatalog.TODAY })
    }

    @Test
    fun dailySummarySchemaRequiresEnteredAtAndTimeZone() {
        val input = JSONObject(catalog.getToolSchemaJson(TodoCatalog.TODAY)).getJSONObject("inputSchema")
        assertEquals(setOf("enteredAt", "timeZone"), input.getJSONArray("required").toSet())
        input.getJSONObject("properties").keys().asSequence().forEach {
            assertEquals("string", input.getJSONObject("properties").getJSONObject(it).getString("type"))
        }
        val output = JSONObject(catalog.getToolSchemaJson(TodoCatalog.TODAY)).getJSONObject("outputSchema")
        assertEquals("object", output.getString("type"))
        assertEquals(setOf("completed", "due", "overdue"), output.getJSONArray("required").toSet())
    }

    @Test
    fun capabilitiesOnlyReferenceTheirOwnTools() {
        val toolIds = tools().map { it.getString("id") }.toSet()
        capabilities().forEach { capability ->
            assertTrue(capability.getString("id").matches(Regex("[A-Za-z0-9_.-]{1,128}")))
            val referenced = capability.getJSONArray("toolIds").toSet()
            assertTrue(referenced.isNotEmpty())
            assertTrue("引用了不存在的工具：${referenced - toolIds}", toolIds.containsAll(referenced))
            assertTrue(capability.getJSONArray("examples").length() > 0)
            val instructions = capability.getJSONArray("instructions")
            assertTrue(instructions.length() > 0)
            (0 until instructions.length()).forEach { index ->
                val mentions = Regex("\\{\\{tool:([A-Za-z0-9_.-]+)\\}\\}")
                    .findAll(instructions.getString(index))
                    .map { it.groupValues[1] }
                    .toSet()
                assertTrue("指令里引用了别的能力的工具：${mentions - referenced}", referenced.containsAll(mentions))
            }
        }
    }

    /** Host 用 ToolSchema 校验声明与运行结果；这里用 Host 实际发来的样例走一遍。 */
    @Test
    fun hostSamplePayloadsMatchDeclaredSchemas() {
        val today = JSONObject().put("enteredAt", "2026-12-01T09:30:00+08:00").put("timeZone", "Asia/Shanghai")
        assertTrue(ToolSchema.matches(today, TodoCatalog.todayInput))
        assertFalse(ToolSchema.matches(JSONObject().put("enteredAt", "2026-12-01T09:30:00Z"), TodoCatalog.todayInput))

        val item = JSONObject().put("id", 1L).put("title", "写周报").put("status", "pending").put("priority", "high")
        assertTrue(ToolSchema.matches(item, TodoCatalog.todoOutput))
        assertTrue(
            ToolSchema.matches(
                JSONObject().put("completed", JSONArray().put(item)).put("due", JSONArray()).put("overdue", JSONArray()),
                TodoCatalog.todayOutput,
            ),
        )

        assertTrue(ToolSchema.matches(JSONObject().put("title", "写周报"), TodoCatalog.createInput))
        assertFalse(ToolSchema.matches(JSONObject().put("title", "写周报").put("priority", "urgent"), TodoCatalog.createInput))
        assertTrue(ToolSchema.matches(JSONObject().put("todos", JSONArray().put(item)).put("total", 1), TodoCatalog.listOutput))
    }

    private fun JSONArray.toSet(): Set<String> = (0 until length()).map(::getString).toSet()
}
