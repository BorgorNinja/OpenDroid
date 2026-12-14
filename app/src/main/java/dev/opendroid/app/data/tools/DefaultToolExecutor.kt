package dev.opendroid.app.data.tools

import android.content.Context

class DefaultToolExecutor(
    private val context: Context,
    private val questionGate: UserQuestionGate? = null,
    private val sharedFolderUri: String? = null,
) : ToolExecutor {

    private val fileTools: FileTools = FileTools(context, sharedFolderUri)
    private val webTools: WebTools = WebTools()
    private val systemTools: SystemTools = SystemTools(context)
    private val debianTools: DebianTools = DebianTools(context)
    private val askUserTool: AskUserTool = AskUserTool(questionGate)

    override suspend fun execute(invocation: ToolInvocation): ToolOutcome =
        when (invocation.name) {
            "ask_user_question" -> askUserTool.execute(invocation)
            "list_files", "read_file", "write_file", "edit_file", "search_files", "glob_files" ->
                fileTools.execute(invocation)
            "web_fetch", "web_search" ->
                webTools.execute(invocation)
            "execute_command", "device_info" ->
                systemTools.execute(invocation)
            "debian_status", "debian_install", "debian_exec", "debian_remove" ->
                debianTools.execute(invocation)
            else -> ToolOutcome.Err("unknown tool")
        }
}
