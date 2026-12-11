package com.devbao.folioagent.todo

import android.app.Application
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * 进程级单例：目录、数据库、鉴权器和执行器都挂在这里，Service 只做 AIDL 转发。
 * Service 可能被系统多次创建，重活放在 Application 里可以避免重复打开数据库。
 */
internal class TodoPluginApplication : Application() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var catalog: PluginCatalogModel
        private set
    lateinit var store: TodoStore
        private set
    lateinit var authenticator: HostAuthenticator
        private set
    lateinit var dispatcher: ToolDispatcher
        private set

    override fun onCreate() {
        super.onCreate()
        store = TodoStore(this)
        catalog = TodoCatalog.build(packageName)
        authenticator = HostAuthenticator(this)
        dispatcher = ToolDispatcher(scope, SystemClock::elapsedRealtime, TodoHandlers.handlers(store))
    }

    override fun onTerminate() {
        scope.cancel()
        store.close()
        super.onTerminate()
    }
}
