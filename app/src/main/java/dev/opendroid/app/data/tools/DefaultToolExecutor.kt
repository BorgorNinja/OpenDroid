package dev.opendroid.app.data.tools

import android.content.Context

class DefaultToolExecutor(private val context: Context) : ToolExecutor {

    private val fileTools: FileTools = FileTools(Workspace.dir(context))
    private val webTools: WebTools = WebTools()
    private val systemTools: SystemTools = SystemTools(context)

    override suspend fun execute(invocation: ToolInvocation): ToolOutcome =
        when (invocation.name) {
            "list_files", "read_file", "write_file", "edit_file", "search_files", "glob_files" ->
                fileTools.execute(invocation)
            "web_fetch", "web_search" ->
                webTools.execute(invocation)
            "execute_command", "device_info" ->
                systemTools.execute(invocation)
            else -> ToolOutcome.Err("unknown tool")
        }
}
