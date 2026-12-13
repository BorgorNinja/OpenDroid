package dev.opendroid.app

import dev.opendroid.app.data.demo.DemoAgentRepository
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.MessageKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoRepoTest {

    @Test
    fun `seed sessions, messages and diff exist without a server`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = DemoAgentRepository(scope = scope)
            val sessions = repo.listSessions()
            assertTrue(sessions.size >= 3)
            assertEquals("Fix the login redirect bug", sessions.first().title)

            val messages = repo.fetchMessages("demo-1")
            assertTrue(messages.any { it.kind == MessageKind.User })
            assertTrue(messages.any { it.kind == MessageKind.Assistant })

            val created = repo.createSession("hello", "plan")
            assertEquals("plan", created.agentId)
            assertTrue(repo.fetchMessages(created.id).isEmpty())

            val diff: List<DiffFile> = repo.fetchDiff("demo-1")
            assertEquals("src/auth/callback.ts", diff.single().path)
            assertTrue(repo.testConnection().contains("Demo"))
            assertTrue(repo.listModels().any { it.ref == "anthropic/claude-sonnet-5-5" })
        } finally {
            scope.cancel()
        }
    }
}
