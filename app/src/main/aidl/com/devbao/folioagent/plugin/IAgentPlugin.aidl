package com.devbao.folioagent.plugin;

import com.devbao.folioagent.plugin.IToolCallback;

interface IAgentPlugin {
    String getPluginInfoJson();
    String listToolsJson();
    String getToolSchemaJson(String localToolId);
    String invokeTool(String localToolId, String argumentsJson);
    int startTool(String requestJson, IToolCallback callback);
    oneway void cancelTool(String requestId);
    String listCapabilitiesJson();
}
