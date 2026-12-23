package dev.phonepilot.app

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import dev.phonepilot.core.Agent
import dev.phonepilot.core.Archive
import dev.phonepilot.core.CodexProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

sealed interface InstallState {
    data object Missing : InstallState
    /** [progress] is 0..1, or null when unknown. */
    data class Working(val step: Int, val progress: Float?) : InstallState
    data class Failed(val reason: String) : InstallState
    data object Ready : InstallState
}

/**
 * A small Ubuntu folder inside the app's private storage, with Claude Code or Codex in it.
 * proot makes programs see that folder as `/`; no root access is involved.
 */
class LinuxEnv(private val context: Context) {
    private val base = File(context.filesDir, "linux")
    private val rootfs = File(base, "rootfs")
    private val temp = File(base, "tmp")
    val home = File(rootfs, "root")

    /** Holds the hash of the installed version. */
    private fun marker(agent: Agent) = File(base, if (agent == Agent.CLAUDE) "installed" else "installed-codex")

    /** Keeps an agent during an update and after a failed one, as the old version still works. */
    val installed = MutableStateFlow(Agent.entries.filter { marker(it).exists() }.toSet())

    /** The latest installation. */
    val state = MutableStateFlow(if (installed.value.isNotEmpty()) InstallState.Ready else InstallState.Missing)

    private class Platform(val ubuntu: String, val sha256: String, val npm: String, val codex: String, val codexFile: String)

    /** One download from npm: where the program is in it, and the hash it must have. */
    private class Release(val url: String, val integrity: String, val path: String)

    // The first match counts: emulators on a PC also list ARM, which they only translate for apps.
    private val platform = Build.SUPPORTED_ABIS.firstNotNullOfOrNull {
        when (it) {
            "arm64-v8a" -> Platform("arm64", "04207713ece899c3740823d33690441ad3a7f0ded1101aca744e2b0f37ac7ff2", "linux-arm64",
                "8biBqj5XLrjfB1PKB5/WlZjKUGhQ8koRBVi5CIRwg97ZXlcd039vizJ3gOfr/3z/0sUaI+9Rx8GVEtS+fsQ5sA==", "aarch64-unknown-linux-musl")
            "x86_64" -> Platform("amd64", "c1e67ef7b17a6300e136118bd1dc04725009cb376c1aad10abcf8cd453628d58", "linux-x64",
                "J4NDVus5omTCK+onN+a8KFUcXmP2ddc3FB/FPikrGQfIU5eJyMZ/5gu5bvp49+9pbbvx2YwO6VDMqmT+arcyQg==", "x86_64-unknown-linux-musl")
            else -> null
        }
    }

    /** Installs what is missing for [agent], or updates it if all is there. */
    fun install(scope: CoroutineScope, agent: Agent) {
        if (state.value is InstallState.Working) return
        state.value = InstallState.Working(R.string.step_linux, null)
        scope.launch(Dispatchers.IO) {
            state.value = try {
                run(agent)
                installed.value += agent
                InstallState.Ready
            } catch (e: IOException) {
                InstallState.Failed(if (isOffline(e)) context.getString(R.string.no_internet) else e.message ?: e.javaClass.simpleName)
            } catch (e: JSONException) {
                InstallState.Failed("Unexpected answer from the download server")
            }
        }
    }

    private fun run(agent: Agent) {
        val platform = platform ?: throw IOException("This phone's processor is not supported (64-bit is needed)")
        base.mkdirs()
        temp.mkdirs()
        val linuxDone = File(base, "linux-done")
        if (base.usableSpace < (if (linuxDone.exists()) 700L else 1000L) * 1_000_000) throw IOException("Not enough free space. Free up 1 GB and try again.")

        if (!linuxDone.exists()) {
            val file = File(base, "ubuntu.tar.gz")
            download("$UBUNTU/ubuntu-base-24.04.4-base-${platform.ubuntu}.tar.gz", file, R.string.step_linux, "SHA-256") { hash ->
                hash.joinToString("") { "%02x".format(it) } == platform.sha256
            }
            state.value = InstallState.Working(R.string.step_unpack, null)
            rootfs.deleteRecursively()
            rootfs.mkdirs()
            file.inputStream().use { Archive.extract(it, rootfs) }
            File(rootfs, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
            file.delete()
            linuxDone.createNewFile()
        }

        val step = if (agent == Agent.CLAUDE) R.string.step_claude else R.string.step_codex
        state.value = InstallState.Working(step, null)
        val release = release(agent, platform)
        val marker = marker(agent)
        if (marker.exists() && marker.readText() == release.integrity) return
        val target = program(agent).removePrefix("/")
        val file = File(base, "agent.tgz")
        download(release.url, file, step, "SHA-512") { Base64.encodeToString(it, Base64.NO_WRAP) == release.integrity }
        state.value = InstallState.Working(R.string.step_unpack, null)
        val fresh = File(rootfs, "$target.new")
        file.inputStream().use { Archive.extract(it, rootfs, { path -> if (path == release.path) "$target.new" else null }) }
        file.delete()
        fresh.setExecutable(true, false)

        state.value = InstallState.Working(R.string.step_check, null)
        val (code, output) = capture(listOf("/$target.new", "--version"))
        if (code != 0) {
            fresh.delete()
            throw IOException("${if (agent == Agent.CLAUDE) "Claude Code" else "Codex"} does not run on this phone (code $code). ${output.takeLast(300)}")
        }
        if (agent == Agent.CODEX) prepareCodex("/$target.new")
        if (!fresh.renameTo(File(rootfs, target))) throw IOException("Could not finish the setup")
        marker.writeText(release.integrity)
    }

    private fun release(agent: Agent, platform: Platform): Release {
        // Codex is pinned: which tools it gives the model was checked with this version.
        if (agent == Agent.CODEX) return Release(
            "$NPM/@openai/codex/-/codex-${CodexProtocol.VERSION}-${platform.npm}.tgz", platform.codex, "package/vendor/${platform.codexFile}/bin/codex",
        )
        val latest = JSONObject(fetch("$NPM/@anthropic-ai%2Fclaude-code-${platform.npm}/latest")).getJSONObject("dist")
        val url = latest.getString("tarball")
        if (!url.startsWith("$NPM/")) throw IOException("Unexpected download address")
        return Release(url, latest.getString("integrity").removePrefix("sha512-"), "package/claude")
    }

    /** Writes the list of models with only the phone tools, and the certificates that this small Ubuntu lacks. */
    private fun prepareCodex(program: String) {
        val folder = File(home, CODEX_HOME).apply { mkdirs() }
        writeCertificates()
        val (code, output) = capture(listOf(program, "debug", "models"))
        val json = output.lines().firstOrNull { it.startsWith("{") }.orEmpty()
        val catalog = try { CodexProtocol.catalog(json) } catch (_: IllegalArgumentException) { null }
        if (code != 0 || catalog == null) throw IOException("Codex could not list its models (code $code). ${output.takeLast(300)}")
        File(folder, "models.json").writeText(catalog)
    }

    /** The certificates that Android itself trusts, without those a user or a company added. */
    private fun writeCertificates() {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val text = store.aliases().toList().filter { it.startsWith("system:") }.mapNotNull { store.getCertificate(it) }.joinToString("") {
            "-----BEGIN CERTIFICATE-----\n${Base64.encodeToString(it.encoded, Base64.DEFAULT).trim()}\n-----END CERTIFICATE-----\n"
        }
        File(rootfs, CERTIFICATES).apply { parentFile!!.mkdirs() }.writeText(text)
    }

    private fun open(url: String, from: Long = 0): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        return c
    }

    private fun isOffline(e: IOException) =
        e is UnknownHostException || e is SocketException || e is SocketTimeoutException || e is SSLException

    private fun fetch(url: String): String {
        var attempt = 0
        while (true) {
            try {
                val c = open(url)
                if (c.responseCode != 200) throw IOException("Download failed (${c.responseCode})")
                return c.inputStream.bufferedReader().use { it.readText() }
            } catch (e: IOException) {
                if (++attempt >= ATTEMPTS) throw e
                Thread.sleep(pause(attempt))
            }
        }
    }

    /** Mobile connections often drop for some seconds; all tries together wait about a minute. */
    private fun pause(attempt: Int) = minOf(2000L * attempt, 10_000L)

    /** Downloads to [file], continuing a partial one, and deletes it if [valid] rejects its hash. */
    private fun download(url: String, file: File, step: Int, algorithm: String, valid: (ByteArray) -> Boolean) {
        // The name marks which download a partial file belongs to.
        val part = File(base, "part-" + url.hashCode().toUInt().toString(16))
        base.listFiles { f -> f.name.startsWith("part-") && f != part }?.forEach { it.delete() }
        var attempt = 0
        while (true) {
            val before = part.length()
            try {
                val c = open(url, before)
                val resumed = c.responseCode == 206
                // 416: the partial file already holds everything.
                if (c.responseCode != 416) {
                    if (c.responseCode != 200 && !resumed) throw IOException("Download failed (${c.responseCode})")
                    var done = if (resumed) part.length() else 0L
                    val total = done + c.contentLengthLong
                    java.io.FileOutputStream(part, resumed).use { out ->
                        c.inputStream.use { input ->
                            val buffer = ByteArray(1 shl 16)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                state.value = InstallState.Working(step, if (total > 0) done.toFloat() / total else null)
                            }
                        }
                    }
                    if (done < total) throw IOException("The connection was lost")
                }
                break
            } catch (e: IOException) {
                if (part.length() > before) attempt = 0
                if (++attempt >= ATTEMPTS) throw e
                Thread.sleep(pause(attempt))
            }
        }
        val digest = MessageDigest.getInstance(algorithm)
        part.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        if (!valid(digest.digest())) {
            part.delete()
            throw IOException("The download was damaged. Try again.")
        }
        if (!part.renameTo(file)) throw IOException("Could not save the download")
    }

    /** The full command line that runs [program] inside the Linux folder. */
    fun command(program: List<String>): List<String> {
        home.mkdirs()
        temp.mkdirs()
        writeDns()
        val native = context.applicationInfo.nativeLibraryDir
        return buildList {
            add("$native/libproot.so")
            addAll(listOf("-r", rootfs.path, "-0", "--link2symlink", "--kill-on-exit", "-w", "/root"))
            listOf("/dev", "/proc", "/sys", "${temp.path}:/tmp", "${temp.path}:/dev/shm").forEach { add("-b"); add(it) }
            // Android hides some of these; programs expect them to be readable.
            fakeProc().forEach { (path, file) -> add("-b"); add("${file.path}:$path") }
            addAll(program)
        }
    }

    fun environment(extra: Map<String, String> = emptyMap()) = mapOf(
        "PROOT_LOADER" to "${context.applicationInfo.nativeLibraryDir}/libproot-loader.so",
        "PROOT_TMP_DIR" to temp.path,
        "HOME" to "/root",
        "USER" to "root",
        "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "TERM" to "xterm-256color",
        "LANG" to "C.UTF-8",
        "TMPDIR" to "/tmp",
        "NO_PROXY" to "127.0.0.1,localhost",
        // The app updates Claude Code, not Claude Code itself.
        "DISABLE_AUTOUPDATER" to "1",
        // Phone tools may wait for the user's answer.
        "MCP_TOOL_TIMEOUT" to "300000",
        // Starts faster.
        "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC" to "1",
        "CODEX_HOME" to "/root/$CODEX_HOME",
    ) + (if (File(rootfs, CERTIFICATES).exists()) mapOf("SSL_CERT_FILE" to "/$CERTIFICATES") else emptyMap()) + extra

    @Throws(IOException::class)
    fun start(program: List<String>, extra: Map<String, String> = emptyMap()): Process =
        ProcessBuilder(command(program)).directory(base).apply {
            environment().clear()
            environment().putAll(this@LinuxEnv.environment(extra))
        }.start()

    /** Runs a short command and returns its exit code and output. */
    fun capture(program: List<String>, seconds: Long = 60): Pair<Int, String> {
        val process = ProcessBuilder(command(program)).directory(base).redirectErrorStream(true).apply {
            environment().clear()
            environment().putAll(this@LinuxEnv.environment())
        }.start()
        process.outputStream.close()
        val output = StringBuffer()
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().forEachLine { output.append(it).append('\n') }
            } catch (_: IOException) {
                // Killed below.
            }
        }.apply { start() }
        val finished = process.waitFor(seconds, TimeUnit.SECONDS)
        if (!finished) kill(process)
        reader.join(2000)
        return (if (finished) process.exitValue() else -1) to output.toString().trim()
    }

    /** proot ignores the polite signal that Process.destroy sends; when it dies, its programs die too. */
    fun kill(process: Process) {
        if (!process.isAlive) return
        val pid = Regex("pid=(\\d+)").find(process.toString())?.groupValues?.get(1)?.toIntOrNull()
        try {
            if (pid != null) Os.kill(pid, OsConstants.SIGKILL) else process.destroyForcibly()
        } catch (_: ErrnoException) {
            // Already gone.
        }
    }

    private fun writeDns() {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val servers = manager.getLinkProperties(manager.activeNetwork)?.dnsServers.orEmpty()
            .mapNotNull { it.hostAddress }.filterNot { '%' in it }
        val file = File(rootfs, "etc/resolv.conf")
        file.delete() // Ubuntu ships a link here.
        file.writeText((servers + listOf("8.8.8.8", "1.1.1.1")).distinct().take(3).joinToString("") { "nameserver $it\n" })
    }

    private fun fakeProc(): Map<String, File> {
        val dir = File(base, "proc").apply { mkdirs() }
        val cpus = Runtime.getRuntime().availableProcessors()
        val line = "1000 0 1000 100000 0 0 0 0 0 0"
        return mapOf(
            "/proc/stat" to "cpu  $line\n" + (0 until cpus).joinToString("") { "cpu$it $line\n" } + "ctxt 1\nbtime 1700000000\nprocesses 1\n",
            "/proc/loadavg" to "0.10 0.10 0.10 1/100 100\n",
            "/proc/uptime" to "10000.00 10000.00\n",
            "/proc/version" to "Linux version 6.1.0 (phone-pilot) #1 SMP\n",
        ).filterKeys { path -> try { File(path).inputStream().use { it.read() }; false } catch (_: IOException) { true } }
            .mapValues { (path, text) -> File(dir, path.substringAfterLast('/')).apply { writeText(text) } }
    }

    companion object {
        const val CODEX_HOME = "codex"
        private const val CERTIFICATES = "etc/ssl/certs/phone-pilot.crt"
        /** Where an agent is inside the Linux folder. */
        fun program(agent: Agent) = if (agent == Agent.CLAUDE) "/usr/local/bin/claude" else "/usr/local/bin/codex"
        private const val UBUNTU = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release"
        private const val ATTEMPTS = 9
        private const val NPM = "https://registry.npmjs.org"
    }
}
