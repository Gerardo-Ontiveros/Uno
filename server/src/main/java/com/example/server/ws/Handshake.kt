package com.example.server.ws

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

/** Handshake HTTP → WebSocket (RFC 6455 §4.2). */
object Handshake {
    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    private const val MAX_HEADER_BYTES = 8192

    class Request(val method: String, val path: String, val headers: Map<String, String>)

    fun acceptKey(key: String): String {
        val sha1 = MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(Charsets.ISO_8859_1))
        return Base64.getEncoder().encodeToString(sha1)
    }

    /** Lee hasta la línea en blanco. Devuelve null si el EOF llega antes o la cabecera es demasiado grande. */
    fun readRequestText(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var matched = 0 // progreso dentro de \r\n\r\n
        while (buf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            matched = when {
                b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return buf.toString(Charsets.ISO_8859_1.name())
        }
        return null
    }

    fun parseRequest(text: String): Request? {
        val lines = text.split("\r\n")
        val parts = lines.firstOrNull()?.split(" ") ?: return null
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return null
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx <= 0) return null
            val name = line.substring(0, idx).trim().lowercase()
            val value = line.substring(idx + 1).trim()
            headers[name] = headers[name]?.let { "$it, $value" } ?: value
        }
        return Request(parts[0], parts[1], headers)
    }

    /** Respuesta HTTP completa que corresponde a [request]; [upgraded] indica si es el 101. */
    class Response(val bytes: ByteArray, val upgraded: Boolean)

    fun respond(request: Request?): Response {
        if (request == null) return reject("400 Bad Request")
        val upgrade = request.headers["upgrade"]?.split(',')?.any { it.trim().equals("websocket", true) } == true
        val key = request.headers["sec-websocket-key"]
        val keyOk = key != null && runCatching { Base64.getDecoder().decode(key).size == 16 }.getOrDefault(false)
        if (request.method != "GET" || !upgrade || !keyOk) return reject("400 Bad Request")

        val version = request.headers["sec-websocket-version"]
        if (version != null && version.trim() != "13") {
            return reject("426 Upgrade Required", "Sec-WebSocket-Version: 13\r\n")
        }

        val text = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: ${acceptKey(key!!)}\r\n\r\n"
        return Response(text.toByteArray(Charsets.ISO_8859_1), upgraded = true)
    }

    private fun reject(status: String, extraHeaders: String = ""): Response {
        val text = "HTTP/1.1 $status\r\n${extraHeaders}Content-Length: 0\r\nConnection: close\r\n\r\n"
        return Response(text.toByteArray(Charsets.ISO_8859_1), upgraded = false)
    }

    /** Hace el handshake completo. true si la conexión quedó en modo WebSocket. */
    fun perform(input: InputStream, output: OutputStream): Boolean {
        val text = readRequestText(input)
        val response = respond(text?.let { parseRequest(it) })
        try {
            output.write(response.bytes)
            output.flush()
        } catch (_: IOException) {
            return false
        }
        return response.upgraded
    }
}
