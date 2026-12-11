# FolioAgent 待办插件

一个独立 APK 形式的 FolioAgent 插件，把「待办事项」交给模型管理：建、查、改、完成、重开、删除，外加 Host 今日页用的当日汇总。插件通过 AIDL 向 Host 发布 7 个工具和 1 个能力，数据全部存在本机 SQLite，不联网、不申请任何权限。

## 目录结构

```
todo-plugin/
├── app/src/main/aidl/com/devbao/folioagent/plugin/   # Host 与插件之间的 AIDL 契约（与 Host 仓库保持一致）
├── app/src/main/java/com/devbao/folioagent/
│   ├── plugin/                                       # 协议常量、Schema 校验（复制自 Host，勿按插件需求改动）
│   └── todo/
│       ├── TodoCatalog.kt      # 工具、能力、今日汇总的声明与 Schema
│       ├── TodoHandlers.kt     # 工具 ID → 业务实现
│       ├── TodoStore.kt        # SQLite 存储、请求回执表
│       ├── TodoArgs.kt         # 入参解析与校验规则
│       ├── TodoErrors.kt       # INVALID_ARGUMENT / CONFLICT 的专用异常
│       ├── ToolDispatcher.kt   # Request 解析、去重、并发控制、回执
│       ├── HostAuthenticator.kt# 校验调用方 UID、包集合与 Host 签名
│       ├── TodoPluginApplication.kt
│       └── TodoPluginService.kt# 唯一导出的 Service，逐个方法先鉴权
└── app/src/test/java/com/devbao/folioagent/todo/     # 目录契约测试 + 执行器行为测试
```

## 工具

| 工具 ID | 用途 | 副作用 | 需要审批 |
| --- | --- | --- | --- |
| `todo.create` | 新建待办，可带备注、计划日期、优先级 | write | 是 |
| `todo.list` | 按状态/计划日期/关键词查询，返回总数与最多 20 条 | read_only | 否 |
| `todo.get` | 按 id 读取单条 | read_only | 否 |
| `todo.update` | 改标题、备注、计划日期、优先级；传空串表示清空 | write | 是 |
| `todo.complete` | 标记完成，重复调用不改变原完成时间 | write | 是 |
| `todo.reopen` | 撤回完成，未完成时是空操作 | write | 是 |
| `todo.delete` | 删除且不可恢复 | write | 是 |

7 个工具都属于能力 `todo.manage`（`categoryIds = ["tasks"]`）。写操作统一 `requiresApproval = true`，让 Host 每次都能让用户确认。

另有今日汇总 `todo.today`：它登记在 `pluginInfo.dailySummaryTool` 里，**不出现在 `listToolsJson()`**，也不被任何能力引用。Host 用自己的时间传给插件：

- `enteredAt`：进入今日页的时间点；
- `timeZone`：展示用的时区。

返回三组，各最多 20 条：`completed`（该时区当天零点到 `enteredAt` 之间完成的）、`due`（计划日期是当天且未完成）、`overdue`（计划日期早于当天且未完成）。

## 构建与测试

```bash
cd todo-plugin
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。

单测覆盖声明契约（ID 唯一、Schema 只用受支持的关键字、能力引用的工具存在、今日汇总 schema 的必需字段）和执行器行为（同 `requestId` 只执行一次、载荷不同报冲突、取消回执 `OUTCOME_UNKNOWN`、参数错误不写入）。

## 装到 Host 上

1. **登记签名指纹。** 用 Android SDK 读当前 APK 的证书指纹：

   ```bash
   $ANDROID_HOME/build-tools/37.0.0/apksigner verify --print-certs app/build/outputs/apk/debug/app-debug.apk
   ```

   把 SHA-256 摘要（小写十六进制）写进 Host 的 `app/src/main/res/raw/trusted_plugins.json`，键是插件包名，值是允许的指纹数组：

   ```json
   {
     "com.devbao.folioagent.todo": ["<上一步的小写 SHA-256>"]
   }
   ```

   Host 做的是**精确集合比较**，多一个、少一个或者换签名都不通过。当前 debug APK 用的是本机 `~/.android/debug.keystore`，重新构建后指纹不变；换成发布签名后需要重新登记。

2. **重建并安装 Host**（`./gradlew :app:assembleDebug`），再安装本插件的 APK。

3. 打开 Host 的「插件管理」，找到「FolioAgent 待办插件」并启用。**新插件默认停用**，不做这一步 Host 永远不会调用它。

## 鉴权

两个方向都要验证：

- **Host → 插件**：每个 AIDL 方法第一行都调用 `HostAuthenticator.requireTrustedHostUid()`，核对调用方 UID、该 UID 只属于 `com.devbao.folioagent` 一个包、以及 Host 的签名。失败抛 `SecurityException`。`AndroidManifest.xml` 里的 `<queries>` 让插件能查到 Host 的包信息。
- **插件 → Host**：由 Host 侧的 `trusted_plugins.json` 完成，见上一步。

`HostAuthenticator.pinnedHostSigners` 默认为空，此时插件信任「与插件自身签名相同」的 Host，方便在本机用同一个 debug keystore 联调。独立分发时应把它填成 Host 发布签名的 SHA-256 小写指纹集合，否则任何人都能用自签名的假 Host 诱导插件执行工具。

## 数据与幂等

- `todos.db` 里 `todos` 存待办，`requests` 存已处理过的 `requestId` 与回执。
- 时间列存 epoch 毫秒：ISO 字符串的小数位长度不固定，直接按字符串比较会让顺序错乱；读出时再用 `Instant.toString()` 转回 UTC ISO。
- 写工具在一个事务里先查 `requests`：命中就把上次的回执原样返回，不重复执行。这样 Host 在网络重试或进程重启后重发同一个请求，不会出现两条待办。执行器内存层还会拦住同进程内的重复请求，并在完成后 30 秒内复放结果。
- `requests` 只保留最近 256 条，避免无限增长。

## 排查

| 现象 | 先看什么 |
| --- | --- |
| 插件管理里没有这个插件 | `trusted_plugins.json` 是否登记了本包名、指纹是否与当前 APK 一致；Service 是否带 `com.devbao.folioagent.action.PLUGIN_SERVICE` |
| 出现在列表但「当前不可用」 | Service 是否 `exported`、应用或 Service 是否被系统停用、同一包里是否有多个带该 action 的 Service |
| 工具调不到 | 是否在「插件管理」里启用了；本轮对话是否绑定了该能力集 |
| 执行报 `OUTCOME_UNKNOWN` | 请求被取消或进程在写入后中断；同一 `requestId` 重发会拿到已落盘的回执 |
