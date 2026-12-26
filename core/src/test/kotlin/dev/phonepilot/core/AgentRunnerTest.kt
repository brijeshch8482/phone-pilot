package dev.phonepilot.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The real runner, server and tools with a simulated phone and scripted agents. */
class AgentRunnerTest {
    @get:Rule val temp = TemporaryFolder()

    private val session = Session()
    private lateinit var server: PilotServer
    private lateinit var runner: AgentRunner
    private val launched = mutableListOf<Process>()
    @Volatile private var agent = Agent.CLAUDE
    @Volatile private var identity = "a"
    @Volatile private var warm = false

    private fun script(name: String) =
        temp.newFile(name).apply { writeText(AgentRunnerTest::class.java.getResource("/$name")!!.readText()) }.path

    @Before fun setUp() {
        val scripts = mapOf(Agent.CLAUDE to script("fake_claude.py"), Agent.CODEX to script("fake_codex.py"))
        val launcher = object : AgentLauncher {
            override val ready = true
            override val agent get() = this@AgentRunnerTest.agent
            override val workDir = File(temp.root, "work")
            override val workDirForAgent = workDir.path
            override val model = ""
            override val effort = ""
            override val identity get() = this@AgentRunnerTest.identity
            override fun launch(agent: Agent, args: List<String>, environment: Map<String, String>) =
                ProcessBuilder(listOf("python3", scripts[agent]!!) + args).apply { environment().putAll(environment) }.start().also { launched += it }
            override fun kill(process: Process) { process.destroyForcibly() }
        }
        server = PilotServer(0, { "t" }, PhoneTools(FakePhone(), Policy("me"), FakePrompter(), session)).apply { start() }
        runner = AgentRunner(session, launcher, { "http://127.0.0.1:${server.boundPort}/mcp" }, { "t" }, { warm }).apply { start() }
    }

    @After fun tearDown() {
        runner.close()
        server.close()
    }

    private fun await(): Task {
        repeat(150) {
            if (session.state.value.task?.active == false) return session.state.value.task!!
            Thread.sleep(100)
        }
        error("Timed out: ${session.state.value}")
    }

    private fun finish(prompt: String): Task {
        assertTrue(session.submit(prompt))
        return await()
    }

    private fun result() = session.state.value.log.last { it.kind == EntryKind.RESULT }.text

    @Test fun aHiddenButtonIsAlwaysExplainedTheSameWay() {
        val english = "The “Reserve” button may be hidden from accessibility services by the app. Please press it yourself."
        listOf("[HIDDEN] Reserve", "[HIDDEN] \"Reserve\".", "`[HIDDEN]` Reserve\nSorry.", "[HIDDEN]: Reserve").forEach { assertEquals(english, SystemPrompt.answer(it, hindi = false)) }
        assertEquals("The shirt is open. $english", SystemPrompt.answer("The shirt is open.\n[HIDDEN] Reserve", hindi = false))
        assertEquals("ऐप ने शायद “Reserve” बटन accessibility services से छिपा रखा है। कृपया इसे खुद दबाएँ।", SystemPrompt.answer("[HIDDEN] Reserve", hindi = true))
        assertTrue(SystemPrompt.answer("[HIDDEN]", hindi = false).startsWith("This button may be hidden"))
        assertEquals("Done, OK", SystemPrompt.answer("Done, OK", hindi = false))
    }

    @Test fun runsATaskAndRemovesTheSecret() {
        assertEquals(TaskState.DONE, finish("अरिजीत songs").state)
        assertEquals("Final True, turn 1, earlier false".replace("false", "False"), result())
        assertEquals(1, session.state.value.log.count { it.kind == EntryKind.MESSAGE })
        assertFalse(File(temp.root, "work/mcp.json").exists())
    }

    @Test fun oneClaudeDoesSeveralTasks() {
        warm = true
        repeat(100) { if (launched.isEmpty()) Thread.sleep(50) }
        assertEquals(1, launched.size) // Started before the first task.
        finish("one")
        finish("two")
        assertEquals("Final True, turn 2, earlier False", result())
        assertEquals(1, launched.size)
        identity = "another account"
        finish("three")
        assertEquals("Final True, turn 1, earlier False", result())
        assertTrue(launched.dropLast(1).none { it.isAlive })
    }

    @Test fun aClaudeThatLeftIsReplaced() {
        finish("leave")
        finish("songs")
        assertEquals("Final True, turn 1, earlier False", result())
    }

    @Test fun aNewClaudeIsToldWhatWasSaidBefore() {
        val since = System.currentTimeMillis()
        finish("first task")
        assertTrue(session.submitSpoken("second", since))
        await()
        assertEquals("Final True, turn 2, earlier False", result())
        identity = "b"
        assertTrue(session.submitSpoken("play the first one", since))
        assertEquals(4, session.state.value.task!!.earlier.size)
        await()
        assertEquals("Final True, turn 1, earlier True", result())
    }

    @Test fun otherPeoplesTalkLeavesNoTrace() {
        finish("songs")
        val before = session.state.value.log
        assertTrue(session.submitSpoken("chatter", 0))
        assertEquals(TaskState.IGNORED, await().state)
        assertEquals(before, session.state.value.log)
    }

    @Test fun reportsACrashAndRunsTheNextTask() {
        assertEquals(TaskState.FAILED, finish("crash").state)
        assertEquals("boom", session.state.value.log.last().text)
        assertEquals(TaskState.DONE, finish("songs").state)
    }

    @Test fun stopEndsClaude() {
        session.submit("slow")
        repeat(100) { if (launched.isEmpty()) Thread.sleep(50) }
        Thread.sleep(500)
        session.stop()
        Thread.sleep(800)
        assertFalse(launched.first().isAlive)
        assertEquals(TaskState.DONE, finish("songs").state)
    }

    @Test fun codexDoesTasksToo() {
        agent = Agent.CODEX
        assertEquals(TaskState.DONE, finish("गाने").state)
        assertEquals("Final True", result())
        assertFalse(File(temp.root, "work/config.toml").readText().contains("\"t\""))
        listOf("denied", "nobody").forEach {
            assertEquals(TaskState.FAILED, finish(it).state)
            assertEquals("ChatGPT is signed out. Sign in again from Settings.", session.state.value.log.last().text)
        }
    }

    @Test fun codexModelsGetOnlyThePhoneTools() {
        val out = CodexProtocol.catalog("""{"models":[{"slug":"a","tool_mode":"code_mode_only","shell_type":"unified_exec","context_window":5}]}""")
        val model = parseObject(out)!!.list("models").single()
        assertEquals(listOf("a", "direct", "disabled", "5"), listOf("slug", "tool_mode", "shell_type", "context_window").map { model.text(it) })
    }
}
