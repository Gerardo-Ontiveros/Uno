package com.example.server

import com.example.server.net.GameServer

fun main() {
    val port = System.getenv("PORT")?.let { raw ->
        raw.toIntOrNull()?.takeIf { it in 1..65535 } ?: error("PORT inválido: '$raw'")
    } ?: 8080

    val server = GameServer(port)
    server.start()
    println("Servidor Uno escuchando en 0.0.0.0:${server.boundPort}")
}
