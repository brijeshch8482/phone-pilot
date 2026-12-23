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

/** The real runner, server and tools with a simulated phone and a scripted Claude. */
class ClaudeRunnerTest {
    @get:Rule val temp = TemporaryFolder()

    private val session = Session()
    private lateinit var server: PilotServer
    private lateinit var runner: ClaudeRunner
    private val launched = mutableListOf<Process>()

    @Before fun setUp() {
        val script = temp.newFile("claude.py").apply { writeText(ClaudeRunnerTest::class.java.getResource("/fake_claude.py")!!.readText()) }
        val launcher = object : ClaudeLauncher {
            override val ready = true
            override val workDir = File(temp.root, "work")
            override val workDirForClaude = workDir.path
            override val model = ""
            override fun launch(args: List<String>) = ProcessBuilder(listOf("python3", script.path) + args).start().also { launched += it }
            override fun kill(process: Process) { process.destroyForcibly() }
        }
        server = PilotServer(0, { "t" }, PhoneTools(FakePhone(), Policy("me"), FakePrompter(), session)).apply { start() }
        runner = ClaudeRunner(session, launcher, { "http://127.0.0.1:${server.boundPort}/mcp" }, { "t" }).apply { start() }
    }

    @After fun tearDown() {
        runner.close()
        server.close()
    }

    private fun finish(prompt: String): Task {
        assertTrue(session.submit(prompt))
        repeat(150) {
            if (session.state.value.task?.active == false) return session.state.value.task!!
            Thread.sleep(100)
        }
        error("Timed out: ${session.state.value}")
    }

    @Test fun runsATaskAndRemovesTheSecret() {
        assertEquals(TaskState.DONE, finish("अरिजीत songs").state)
        val log = session.state.value.log
        assertEquals("Final True", log.last { it.kind == EntryKind.RESULT }.text)
        assertEquals(1, log.count { it.kind == EntryKind.MESSAGE })
        Thread.sleep(300)
        assertFalse(File(temp.root, "work/mcp.json").exists())
    }

    @Test fun spokenTasksCarryWhatWasSaidBefore() {
        finish("old task")
        Thread.sleep(5)
        val since = System.currentTimeMillis()
        finish("first task")
        assertTrue(session.submitSpoken("play the first one", since))
        assertEquals(listOf("first task", "Final True"), session.state.value.task!!.earlier.map { it.text })
        repeat(100) { if (session.state.value.task!!.active) Thread.sleep(100) }
        assertEquals(TaskState.DONE, session.state.value.task!!.state)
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
        assertFalse(launched.single().isAlive)
        assertEquals(TaskState.DONE, finish("songs").state)
    }
}
