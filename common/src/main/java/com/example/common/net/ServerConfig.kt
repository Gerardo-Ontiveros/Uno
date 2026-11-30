package com.example.common.net

import kotlinx.coroutines.CoroutineScope

/** Dónde está el servidor y qué conexión usan las apps. */
object ServerConfig {

    /** Servidor desplegado detrás de Cloudflare Tunnel (TLS lo termina Cloudflare). */
    const val URL = "wss://uno.reexxy.com"

    /** true = partida simulada sin servidor ([FakeGameConnection]); false = servidor real. */
    const val USE_FAKE_CONNECTION = false

    fun createConnection(scope: CoroutineScope): GameConnection =
        if (USE_FAKE_CONNECTION) FakeGameConnection(scope) else WebSocketGameConnection(scope)
}
