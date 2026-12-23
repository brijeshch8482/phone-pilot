package dev.phonepilot.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class EntryKind { COMMAND, ACTION, MESSAGE, RESULT, ERROR }

data class LogEntry(val kind: EntryKind, val text: String, val time: Long = System.currentTimeMillis())

/** IGNORED: the microphone heard something that was not meant for the phone. */
enum class TaskState { QUEUED, RUNNING, DONE, FAILED, STOPPED, IGNORED }

/** [spoken] tasks may be misheard; [addressed] ones were said to the app by name. [earlier] is what was said before, so that "play the first one" makes sense. */
data class Task(
    val id: String,
    val prompt: String,
    val state: TaskState,
    val steps: Int = 0,
    val spoken: Boolean = false,
    val addressed: Boolean = false,
    val earlier: List<LogEntry> = emptyList(),
) {
    /** The language to answer in. */
    val hindi = Language.isHindi(prompt)
    val active get() = state == TaskState.QUEUED || state == TaskState.RUNNING
}

data class SessionState(
    val task: Task? = null,
    val log: List<LogEntry> = emptyList(),
)

/** Holds the single current task. Phone tools only work while a task is running. */
class Session(private val maxSteps: () -> Int = { 60 }, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Object()
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> get() = _state

    /** Submits a spoken task, with what was said since [since]. */
    fun submitSpoken(prompt: String, since: Long, addressed: Boolean = false): Boolean = submit(
        prompt, spoken = true, addressed = addressed,
        earlier = _state.value.log.filter { it.time >= since && (it.kind == EntryKind.COMMAND || it.kind == EntryKind.RESULT) }.takeLast(6),
    )

    /** @return false if another task is still active. */
    fun submit(prompt: String, spoken: Boolean = false, addressed: Boolean = false, earlier: List<LogEntry> = emptyList()): Boolean = synchronized(lock) {
        val text = prompt.trim()
        if (text.isEmpty() || _state.value.task?.active == true) return false
        _state.update { it.copy(task = Task(UUID.randomUUID().toString(), text, TaskState.QUEUED, spoken = spoken, addressed = addressed, earlier = earlier)) }
        log(EntryKind.COMMAND, text)
        lock.notifyAll()
        true
    }

    fun stop() = synchronized(lock) {
        if (_state.value.task?.active == true) {
            finish(TaskState.STOPPED)
            log(EntryKind.ERROR, "Stopped by you")
        }
    }

    /** Waits up to [timeoutMs] for a queued task and marks it running. */
    fun take(timeoutMs: Long): Task? = synchronized(lock) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (_state.value.task?.state != TaskState.QUEUED) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return null
            lock.wait(left)
        }
        val running = _state.value.task!!.copy(state = TaskState.RUNNING)
        _state.update { it.copy(task = running) }
        running
    }

    fun isRunning(id: String) =
        _state.value.task?.let { it.id == id && it.state == TaskState.RUNNING } == true

    fun isRunning() = _state.value.task?.state == TaskState.RUNNING

    /** Counts one action. Returns an error message if the action must not run. */
    fun beginStep(): String? = synchronized(lock) {
        val task = _state.value.task
        if (task?.state != TaskState.RUNNING) return "No task is running, or the user stopped it. Do not continue."
        if (task.steps >= maxSteps()) return "Step limit (${maxSteps()}) reached. Stop now and tell the user what is left."
        _state.update { it.copy(task = task.copy(steps = task.steps + 1)) }
        null
    }

    fun event(id: String, type: String, text: String): Boolean = synchronized(lock) {
        if (!isRunning(id)) return false
        when (type) {
            "message" -> log(EntryKind.MESSAGE, text)
            "result" -> { log(EntryKind.RESULT, text); finish(TaskState.DONE) }
            "error" -> { log(EntryKind.ERROR, text); finish(TaskState.FAILED) }
            // What other people said does not belong in the history.
            "ignored" -> {
                _state.update { s -> s.copy(log = s.log.filterIndexed { i, _ -> i != s.log.indexOfLast { it.kind == EntryKind.COMMAND } }) }
                finish(TaskState.IGNORED)
            }
            else -> return false
        }
        true
    }

    fun log(kind: EntryKind, text: String) =
        _state.update { it.copy(log = (it.log + LogEntry(kind, text.take(4000), clock())).takeLast(300)) }

    fun clearLog() = _state.update { it.copy(log = emptyList()) }

    private fun finish(state: TaskState) = _state.update { it.copy(task = it.task?.copy(state = state)) }
}
