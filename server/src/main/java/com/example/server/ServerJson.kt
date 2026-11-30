package com.example.server

import com.example.common.model.ClientMessage
import com.example.common.model.ServerMessage
import kotlinx.serialization.json.Json

/** Inverso de GameJson: el servidor decodifica ClientMessage y codifica ServerMessage. Misma config de Json. */
object ServerJson {

    private val json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
    }

    fun encode(message: ServerMessage): String =
        json.encodeToString(ServerMessage.serializer(), message)

    fun decode(text: String): ClientMessage =
        json.decodeFromString(ClientMessage.serializer(), text)
}
