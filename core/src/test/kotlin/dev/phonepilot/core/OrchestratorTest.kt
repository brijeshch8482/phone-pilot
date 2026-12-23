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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class OrchestratorTest {
    @get:Rule val temp = TemporaryFolder()

    private val session = Session()
    private val replies = LinkedBlockingQueue<String>()
    private val launched = mutableListOf<Process>()
    @Volatile private var agent = Agent.CLAUDE
    private lateinit var orchestrator: Orchestrator

    @Before fun setUp() {
        val script = temp.newFile("fake.py").apply { writeText(OrchestratorTest::class.java.getResource("/fake_orchestrator.py")!!.readText()) }.path
        val launcher = object : AgentLauncher {
            override val ready = true
            override val agent get() = this@OrchestratorTest.agent
            override val workDir = File(temp.root, "work").apply { mkdirs(); File(this, "config.toml").writeText("") }
            override val workDirForAgent = workDir.path
            override val model = ""
            override val effort = ""
            override val identity get() = agent.name
            override fun launch(agent: Agent, args: List<String>, environment: Map<String, String>) =
                ProcessBuilder(listOf("python3", script) + args).start().also { launched += it }
            override fun kill(process: Process) { process.destroyForcibly() }
        }
        orchestrator = Orchestrator(session, launcher, { replies += it }, { true }, limitMs = 3000).apply { start() }
        session.submit("open YouTube")
        session.take(0)
    }

    @After fun tearDown() = orchestrator.close()

    private fun hear(order: String) = orchestrator.hear("=> $order", 0, false)
    private fun reply() = replies.poll(10, TimeUnit.SECONDS)
    private fun todo() = session.state.value.queue.map { it.prompt }
    private fun waitFor(done: () -> Boolean) { repeat(100) { if (done()) return; Thread.sleep(50) }; assertTrue(done()) }

    @Test fun keepsAToDoList() {
        hear("ADD: set an alarm; ADD: राहुल को मैसेज करो")
        assertEquals("ठीक है, इसके बाद।", reply())
        assertEquals(listOf("set an alarm", "राहुल को मैसेज करो"), todo())
        assertTrue(session.isRunning()) // The running task is not disturbed.
        hear("CANCEL: 1")
        assertEquals("Removed.", reply())
        assertEquals(listOf("राहुल को मैसेज करो"), todo())
        session.event(session.state.value.task!!.id, "result", "Done, OK")
        val next = session.take(0)!!
        assertEquals("राहुल को मैसेज करो", next.prompt)
        assertEquals(emptyList<String>(), todo())
        assertEquals(1, launched.size) // One process for the whole conversation.
    }

    @Test fun changesTheRunningTask() {
        hear("ADD: set an alarm")
        reply()
        val old = session.state.value.task!!.id
        hear("CHANGE: open YouTube and play Arijit")
        assertEquals("OK.", reply())
        assertFalse(session.isRunning(old))
        assertEquals("open YouTube and play Arijit", session.take(0)!!.prompt)
        assertEquals(listOf("set an alarm"), todo())
    }

    @Test fun stopsOneAndGoesOnWithTheNext() {
        hear("STOP; ADD: open the clock")
        reply()
        assertEquals("open the clock", session.take(0)!!.prompt)
    }

    @Test fun knowsWhatIsGoingOn() {
        session.beginStep()
        session.log(EntryKind.ACTION, "Open YouTube")
        session.enqueue("set an alarm")
        hear("echo")
        assertEquals("Running now: open YouTube / Its last step: Open YouTube / Waiting 1: set an alarm", reply())
    }

    @Test fun ignoresOtherPeople() {
        val before = session.state.value
        hear("IGNORE")
        hear("SAY: hello")
        assertEquals("hello", reply())
        assertEquals(before, session.state.value)
    }

    @Test fun nothingIsLostWhenItFails() {
        hear("crash")
        waitFor { todo().size == 1 }
        hear("no order at all")
        waitFor { todo().size == 2 }
        hear("slow")
        waitFor { todo().size == 3 }
        hear("SAY: fine")
        assertEquals("fine", reply())
    }

    @Test fun codexCanDoItToo() {
        agent = Agent.CODEX
        hear("ADD: set an alarm")
        assertEquals("OK, that's next.", reply())
        assertEquals(listOf("set an alarm"), todo())
    }

    @Test fun readsOrders() {
        assertEquals(listOf(Order.Add("Tell Mom: I am late"), Order.Stop, Order.Cancel(2)), OrchestratorPrompt.read("**ADD:** Tell Mom: I am late\n- STOP\nCANCEL: 2"))
        assertEquals(null, OrchestratorPrompt.read("I would add this to the list."))
    }

    @Test fun tellsItsOwnVoiceFromTheUser() {
        val said = listOf("WhatsApp: shall I send “I will be late” to Rahul?")
        assertEquals("", Echo.strip("whatsapp shall i send i will be late to rahul", said))
        assertEquals("no wait", Echo.strip("shall I send I will no wait", said))
        assertEquals("send it now please", Echo.strip("send it now please", said))
        assertEquals("open the clock", Echo.strip("open the clock", emptyList()))
    }
}
