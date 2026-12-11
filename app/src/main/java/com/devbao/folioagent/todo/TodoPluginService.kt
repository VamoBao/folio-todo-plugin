package com.devbao.folioagent.todo

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.devbao.folioagent.plugin.IAgentPlugin
import com.devbao.folioagent.plugin.IToolCallback
import kotlinx.coroutines.runBlocking

/**
 * 插件唯一对外的 Service。每个方法的第一行都做 Host 鉴权，之后才读参数或碰数据。
 *
 * 目录查询直接读内存里的声明，不碰数据库，因此可以同步返回；执行入口交给 [ToolDispatcher]，
 * 保证 V2 的 startTool 立即返回受理码，结果通过回调送回。
 */
class TodoPluginService : Service() {

    private val plugin: TodoPluginApplication
        get() = application as TodoPluginApplication

    private val binder = object : IAgentPlugin.Stub() {

        override fun getPluginInfoJson(): String {
            plugin.authenticator.requireTrustedHostUid()
            return plugin.catalog.getPluginInfoJson()
        }

        override fun listToolsJson(): String {
            plugin.authenticator.requireTrustedHostUid()
            return plugin.catalog.listToolsJson()
        }

        override fun getToolSchemaJson(localToolId: String): String {
            plugin.authenticator.requireTrustedHostUid()
            // 未知 ID 说明调用方拿的是过期清单，回空串让 Host 把该工具标成不可用即可。
            return runCatching { plugin.catalog.getToolSchemaJson(localToolId) }.getOrDefault("")
        }

        override fun invokeTool(localToolId: String, argumentsJson: String): String {
            plugin.authenticator.requireTrustedHostUid()
            // 旧接口是同步的，Binder 线程在这里等待执行结束；只用于兼容旧版 Host。
            return runBlocking { plugin.dispatcher.invoke(localToolId, argumentsJson) }
        }

        override fun startTool(requestJson: String, callback: IToolCallback): Int {
            val uid = plugin.authenticator.requireTrustedHostUid()
            return plugin.dispatcher.start(uid, requestJson, callback::onResult)
        }

        override fun cancelTool(requestId: String) {
            val uid = plugin.authenticator.requireTrustedHostUid()
            plugin.dispatcher.cancel(uid, requestId)
        }

        override fun listCapabilitiesJson(): String {
            plugin.authenticator.requireTrustedHostUid()
            return plugin.catalog.listCapabilitiesJson()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}
