package dev.phonepilot.core

import kotlinx.coroutines.flow.MutableSharedFlow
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
    /** The language to answer in. */
    val hindi: Boolean = Language.isHindi(prompt),
    val created: Long = System.currentTimeMillis(),
    /** When the conversation began that a waiting task belongs to. */
    val since: Long = Long.MAX_VALUE,
) {
    val active get() = state == TaskState.QUEUED || state == TaskState.RUNNING
}

data class SessionState(
    val task: Task? = null,
    /** Tasks that start after [task], one after another. */
    val queue: List<Task> = emptyList(),
    val log: List<LogEntry> = emptyList(),
)

/** The end of a task, with its result or error. */
data class Ended(val task: Task, val text: String)

/** Holds the current task and those that wait. Phone tools only work while a task is running. */
class Session(private val maxSteps: () -> Int = { 60 }, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Object()
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> get() = _state

    /** Every ended task. The state alone may skip one when the next follows at once. */
    val ended = MutableSharedFlow<Ended>(extraBufferCapacity = 64)

    /** Submits a spoken task, with what was said since [since]. */
    fun submitSpoken(prompt: String, since: Long, addressed: Boolean = false): Boolean = submit(
        prompt, spoken = true, addressed = addressed,
        earlier = earlier(since),
    )

    private fun earlier(since: Long) =
        _state.value.log.filter { it.time >= since && (it.kind == EntryKind.COMMAND || it.kind == EntryKind.RESULT) }.takeLast(6)

    /** Adds a task that runs when the others are done, or right away if there are none. */
    fun enqueue(
        prompt: String, since: Long = Long.MAX_VALUE, spoken: Boolean = false, addressed: Boolean = false,
        hindi: Boolean = Language.isHindi(prompt), first: Boolean = false,
    ) = synchronized(lock) {
        val text = prompt.trim()
        if (text.isEmpty()) return
        val task = Task(UUID.randomUUID().toString(), text, TaskState.QUEUED, spoken = spoken, addressed = addressed, hindi = hindi, since = since)
        _state.update { it.copy(queue = if (first) listOf(task) + it.queue else it.queue + task) }
        if (_state.value.task?.active != true) startNext()
        lock.notifyAll()
    }

    private fun startNext() {
        val next = _state.value.queue.firstOrNull() ?: return
        val task = next.copy(earlier = if (next.spoken) earlier(next.since) else emptyList(), created = clock())
        _state.update { it.copy(task = task, queue = it.queue.drop(1)) }
        log(EntryKind.COMMAND, task.prompt)
    }

    /** Takes a waiting task off the list. */
    fun cancel(id: String) = synchronized(lock) { _state.update { s -> s.copy(queue = s.queue.filter { it.id != id }) } }

    /** @return false if another task is still active. */
    fun submit(prompt: String, spoken: Boolean = false, addressed: Boolean = false, earlier: List<LogEntry> = emptyList()): Boolean = synchronized(lock) {
        val text = prompt.trim()
        if (text.isEmpty() || _state.value.task?.active == true) return false
        _state.update { it.copy(task = Task(UUID.randomUUID().toString(), text, TaskState.QUEUED, spoken = spoken, addressed = addressed, earlier = earlier)) }
        log(EntryKind.COMMAND, text)
        lock.notifyAll()
        true
    }

    /** Stops the current task and drops the waiting ones. */
    fun stop() = synchronized(lock) {
        _state.update { it.copy(queue = emptyList()) }
        stopCurrent()
    }

    /** Stops the current task. The next one starts after it. */
    fun stopCurrent() = synchronized(lock) {
        if (_state.value.task?.active == true) {
            log(EntryKind.ERROR, "Stopped by you")
            finish(TaskState.STOPPED, "")
        }
    }

    /** Waits up to [timeoutMs] for a queued task and marks it running. */
    fun take(timeoutMs: Long): Task? = synchronized(lock) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            if (_state.value.task?.active != true) startNext()
            if (_state.value.task?.state == TaskState.QUEUED) break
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
            "result" -> { log(EntryKind.RESULT, text); finish(TaskState.DONE, text) }
            "error" -> { log(EntryKind.ERROR, text); finish(TaskState.FAILED, text) }
            // What other people said does not belong in the history.
            "ignored" -> {
                _state.update { s -> s.copy(log = s.log.filterIndexed { i, _ -> i != s.log.indexOfLast { it.kind == EntryKind.COMMAND } }) }
                finish(TaskState.IGNORED, "")
            }
            else -> return false
        }
        true
    }

    fun log(kind: EntryKind, text: String) =
        _state.update { it.copy(log = (it.log + LogEntry(kind, text.take(4000), clock())).takeLast(300)) }

    fun clearLog() = _state.update { it.copy(log = emptyList()) }

    private fun finish(state: TaskState, text: String) {
        _state.update { it.copy(task = it.task?.copy(state = state)) }
        _state.value.task?.let { ended.tryEmit(Ended(it, text)) }
    }
}
