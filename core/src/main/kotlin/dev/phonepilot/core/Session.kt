package dev.phonepilot.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class EntryKind { COMMAND, ACTION, MESSAGE, RESULT, ERROR }

data class LogEntry(val kind: EntryKind, val text: String, val time: Long = System.currentTimeMillis())

enum class TaskState { QUEUED, RUNNING, DONE, FAILED, STOPPED }

data class Task(val id: String, val prompt: String, val state: TaskState, val steps: Int = 0) {
    val active get() = state == TaskState.QUEUED || state == TaskState.RUNNING
}

data class SessionState(
    val task: Task? = null,
    val log: List<LogEntry> = emptyList(),
    val bridgeSeenAt: Long = 0,
)

/** Holds the single current task. Phone tools only work while a task is running. */
class Session(private val maxSteps: () -> Int = { 60 }, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Object()
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> get() = _state

    /** @return false if another task is still active. */
    fun submit(prompt: String): Boolean = synchronized(lock) {
        val text = prompt.trim()
        if (text.isEmpty() || _state.value.task?.active == true) return false
        _state.update { it.copy(task = Task(UUID.randomUUID().toString(), text, TaskState.QUEUED)) }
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
        touchBridge()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (_state.value.task?.state != TaskState.QUEUED) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return null
            lock.wait(left)
        }
        val running = _state.value.task!!.copy(state = TaskState.RUNNING)
        _state.update { it.copy(task = running) }
        touchBridge()
        running
    }

    fun isRunning(id: String): Boolean {
        touchBridge()
        return _state.value.task?.let { it.id == id && it.state == TaskState.RUNNING } == true
    }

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
            else -> return false
        }
        true
    }

    fun log(kind: EntryKind, text: String) =
        _state.update { it.copy(log = (it.log + LogEntry(kind, text.take(4000), clock())).takeLast(300)) }

    fun clearLog() = _state.update { it.copy(log = emptyList()) }

    private fun finish(state: TaskState) = _state.update { it.copy(task = it.task?.copy(state = state)) }

    private fun touchBridge() = _state.update { it.copy(bridgeSeenAt = clock()) }
}
