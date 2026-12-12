package com.workbuddy.gateway.server

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket

data class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? = headers[name.lowercase()]

    fun bodyText(): String = String(body, Charsets.UTF_8)
}

sealed class GwResponse {
    class Json(
        val status: Int,
        val body: String,
        val extra: Map<String, String> = emptyMap(),
    ) : GwResponse()

    class Text(
        val status: Int,
        val body: String,
        val extra: Map<String, String> = emptyMap(),
    ) : GwResponse()

    class Stream(
        val producer: (ChunkWriter) -> Unit,
        val extra: Map<String, String> = emptyMap(),
    ) : GwResponse()
    object Empty : GwResponse()
}

/** 按 chunked 帧往外写，SSE 流式必需。 */
class ChunkWriter(private val out: OutputStream) {

    fun write(text: String) {
        if (text.isEmpty()) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.write(Integer.toHexString(bytes.size).toByteArray())
        out.write(CRLF)
        out.write(bytes)
        out.write(CRLF)
        out.flush()
    }

    /** 写一条 SSE 消息 */
    fun event(json: String) = write("data: $json\n\n")

    fun close() {
        out.write(END)
        out.flush()
    }

    private companion object {
        val CRLF = "\r\n".toByteArray()
        val END = "0\r\n\r\n".toByteArray()
    }
}

/**
 * 极简 HTTP/1.1 服务端：一个 accept 线程 + 每连接一线程，响应完即关连接。
 * 手机上当网关够用，不引第三方 server。
 */
class GwServer(
    private val port: Int,
    private val handler: (HttpRequest) -> GwResponse,
) {

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Volatile
    private var running = false

    fun start() {
        if (running) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(port))
        serverSocket = socket
        running = true
        acceptThread = Thread({
            while (running) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                Thread({ serve(client) }, "gw-conn").apply { isDaemon = true }.start()
            }
        }, "gw-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        acceptThread?.interrupt()
        serverSocket = null
        acceptThread = null
    }

    private fun serve(socket: java.net.Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 120_000
                val input = s.getInputStream()
                val output = s.getOutputStream()
                val request = readRequest(input) ?: return
                val response = try {
                    handler(request)
                } catch (e: Exception) {
                    GwResponse.Json(500, "{\"error\":{\"message\":\"${escape(e.message ?: "内部错误")}\"}}")
                }
                writeResponse(output, response)
            }
        } catch (ignored: Exception) {
            // 客户端断开很正常，不记日志
        }
    }

    private fun readRequest(input: InputStream): HttpRequest? {
        val requestLine = readLine(input) ?: return null
        val parts = requestLine.split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val path = parts[1].substringBefore('?').ifEmpty { "/" }

        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val index = line.indexOf(':')
            if (index <= 0) continue
            headers[line.substring(0, index).trim().lowercase()] = line.substring(index + 1).trim()
        }

        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (length > 0) {
            val buffer = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(buffer, offset, length - offset)
                if (read <= 0) break
                offset += read
            }
            buffer
        } else {
            ByteArray(0)
        }
        return HttpRequest(method, path, headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val value = input.read()
            if (value == -1) return if (builder.isEmpty()) null else builder.toString()
            if (value == '\n'.code) break
            if (value != '\r'.code) builder.append(value.toChar())
        }
        return builder.toString()
    }

    private fun writeResponse(output: OutputStream, response: GwResponse) {
        when (response) {
            is GwResponse.Json -> writeFixed(
                output, response.status, "application/json; charset=utf-8", response.body, response.extra,
            )
            is GwResponse.Text -> writeFixed(
                output, response.status, "text/plain; charset=utf-8", response.body, response.extra,
            )
            is GwResponse.Empty -> writeFixed(output, 204, "text/plain; charset=utf-8", "", emptyMap())
            is GwResponse.Stream -> {
                val head = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/event-stream; charset=utf-8\r\n")
                    append("Cache-Control: no-cache\r\n")
                    append("Connection: close\r\n")
                    append("X-Accel-Buffering: no\r\n")
                    append("Access-Control-Allow-Origin: *\r\n")
                    response.extra.forEach { (k, v) -> append("$k: $v\r\n") }
                    append("Transfer-Encoding: chunked\r\n\r\n")
                }
                output.write(head.toByteArray())
                output.flush()
                val writer = ChunkWriter(output)
                try {
                    response.producer(writer)
                } finally {
                    runCatching { writer.close() }
                }
            }
        }
    }

    private fun writeFixed(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: String,
        extra: Map<String, String>,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 $status ${reason(status)}\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: *\r\n")
            append("Access-Control-Allow-Methods: GET,POST,OPTIONS\r\n")
            extra.forEach { (k, v) -> append("$k: $v\r\n") }
            append("\r\n")
        }
        output.write(head.toByteArray())
        output.write(bytes)
        output.flush()
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> "OK"
    }

    private fun escape(text: String): String = text
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", " ")
}
