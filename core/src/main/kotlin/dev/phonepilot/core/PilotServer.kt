package dev.phonepilot.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * HTTP server on 127.0.0.1 only. `/mcp` is a Model Context Protocol endpoint for
 * Claude Code; `/bridge` hands tasks to the script in Termux. Other apps on the
 * phone can reach localhost, so every request needs the pairing token.
 */
class PilotServer(
    private val port: Int,
    private val token: () -> String,
    private val session: Session,
    private val tools: PhoneTools,
) {
    private var socket: ServerSocket? = null
    private val acceptor = Executors.newSingleThreadExecutor()
    private val workers = ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS, SynchronousQueue())

    val boundPort get() = socket?.localPort ?: -1

    @Throws(IOException::class)
    fun start() {
        val server = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        socket = server
        acceptor.execute {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: IOException) { break }
                try {
                    workers.execute { client.use(::serve) }
                } catch (_: RejectedExecutionException) {
                    client.close()
                }
            }
        }
    }

    fun close() {
        socket?.close()
        acceptor.shutdownNow()
        workers.shutdownNow()
    }

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String)
    private class Response(val status: Int, val json: JsonElement? = null)

    private fun serve(client: Socket) {
        try {
            client.soTimeout = 10_000
            val request = read(BufferedInputStream(client.getInputStream()))
            val response = if (request == null) Response(400) else try { route(request) } catch (_: IllegalArgumentException) { Response(400) }
            val body = response.json?.toString()?.toByteArray() ?: ByteArray(0)
            val head = "HTTP/1.1 ${response.status} ${reasons[response.status]}\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            client.getOutputStream().apply { write(head.toByteArray()); write(body); flush() }
        } catch (_: IOException) {
            // The client went away; nothing to answer.
        } catch (_: InterruptedException) {
            // Shutting down.
        }
    }

    private fun read(input: InputStream): Request? {
        val start = readLine(input)?.split(' ') ?: return null
        if (start.size != 3) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            if (headers.size >= 100) return null
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }
        // Check the token before reading a body from an unknown caller.
        val length = if (authorized(headers)) headers["content-length"]?.toIntOrNull() ?: 0 else 0
        if (length !in 0..MAX_BODY) return null
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return null
            read += n
        }
        val query = start[1].substringAfter('?', "").split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        return Request(start[0], start[1].substringBefore('?'), query, headers, String(body))
    }

    private fun readLine(input: InputStream): String? {
        val out = StringBuilder()
        while (out.length < 8192) {
            when (val c = input.read()) {
                -1 -> return null
                '\n'.code -> return out.removeSuffix("\r").toString()
                else -> out.append(c.toChar())
            }
        }
        return null
    }

    private fun authorized(headers: Map<String, String>): Boolean {
        // Browsers always send Origin on cross-site posts; no legitimate client here does.
        if ("origin" in headers) return false
        val given = headers["authorization"].orEmpty().removePrefix("Bearer ")
        return MessageDigest.isEqual(given.toByteArray(), token().toByteArray())
    }

    private fun route(r: Request): Response {
        if (!authorized(r.headers)) return Response(401)
        return when (r.method to r.path) {
            "GET" to "/bridge/next" -> {
                val seconds = (r.query["wait"]?.toLongOrNull() ?: 25).coerceIn(0, 30)
                val task = session.take(seconds * 1000) ?: return Response(204)
                Response(200, buildJsonObject {
                    put("id", JsonPrimitive(task.id))
                    put("prompt", JsonPrimitive(task.prompt))
                })
            }
            "GET" to "/bridge/status" ->
                Response(200, buildJsonObject { put("running", JsonPrimitive(session.isRunning(r.query["id"].orEmpty()))) })
            "POST" to "/bridge/event" -> {
                val e = parse(r.body)
                val ok = session.event(e.text("id"), e.text("type"), e.text("text"))
                Response(if (ok) 200 else 409, JsonObject(emptyMap()))
            }
            "POST" to "/mcp" -> mcp(parse(r.body))
            "GET" to "/mcp", "DELETE" to "/mcp" -> Response(405)
            else -> Response(404)
        }
    }

    private fun parse(body: String) =
        Json.parseToJsonElement(body) as? JsonObject ?: throw IllegalArgumentException("Expected an object")

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun mcp(message: JsonObject): Response {
        val id = message["id"] ?: return Response(202) // A notification needs no reply.
        val params = message["params"] as? JsonObject ?: JsonObject(emptyMap())
        val result: JsonObject = when (message.text("method")) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", JsonPrimitive(params.text("protocolVersion").takeIf { it in protocols } ?: protocols.first()))
                put("capabilities", buildJsonObject { put("tools", JsonObject(emptyMap())) })
                put("serverInfo", buildJsonObject {
                    put("name", JsonPrimitive("phone-pilot"))
                    put("version", JsonPrimitive("0.1.0"))
                })
            }
            "ping" -> JsonObject(emptyMap())
            "tools/list" -> buildJsonObject { put("tools", tools.describe()) }
            "tools/call" -> toolResult(tools.call(params.text("name"), params["arguments"] as? JsonObject ?: JsonObject(emptyMap())))
            else -> return Response(200, envelope(id, "error", buildJsonObject {
                put("code", JsonPrimitive(-32601))
                put("message", JsonPrimitive("Method not found"))
            }))
        }
        return Response(200, envelope(id, "result", result))
    }

    private fun envelope(id: JsonElement, key: String, value: JsonObject) = buildJsonObject {
        put("jsonrpc", JsonPrimitive("2.0"))
        put("id", if (id is JsonPrimitive) id else JsonNull)
        put(key, value)
    }

    private fun toolResult(r: ToolResult) = buildJsonObject {
        put("content", JsonArray(listOfNotNull(
            buildJsonObject {
                put("type", JsonPrimitive("text"))
                put("text", JsonPrimitive(r.text))
            },
            r.imageBase64?.let {
                buildJsonObject {
                    put("type", JsonPrimitive("image"))
                    put("data", JsonPrimitive(it))
                    put("mimeType", JsonPrimitive("image/jpeg"))
                }
            },
        )))
        put("isError", JsonPrimitive(r.isError))
    }

    private companion object {
        const val MAX_BODY = 1_000_000
        val protocols = listOf("2025-06-18", "2025-03-26", "2024-11-05")
        val reasons = mapOf(200 to "OK", 202 to "Accepted", 204 to "No Content", 400 to "Bad Request", 401 to "Unauthorized",
            404 to "Not Found", 405 to "Method Not Allowed", 409 to "Conflict")
    }
}
