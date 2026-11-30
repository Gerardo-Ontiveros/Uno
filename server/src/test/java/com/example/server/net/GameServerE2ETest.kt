package com.example.server.net

import com.example.common.model.ClientMessage
import com.example.common.model.Role
import com.example.common.model.ServerMessage
import com.example.server.ws.Opcode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import kotlinx.serialization.json.Json

/** Cliente WebSocket crudo contra el servidor real en un puerto efímero. */
class GameServerE2ETest {

    private lateinit var server: GameServer
    private val clients = mutableListOf<Socket>()
    private val json = Json { classDiscriminator = "type"; ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = GameServer(0, "127.0.0.1")
        server.start()
    }

    @After
    fun tearDown() {
        clients.forEach { runCatching { it.close() } }
        server.stop()
    }

    private inner class Client {
        val socket = Socket("127.0.0.1", server.boundPort).also { it.soTimeout = 5000; clients += it }
        val out: OutputStream = socket.getOutputStream()
        val inp = DataInputStream(socket.getInputStream().buffered())

        fun handshake(): String {
            out.write(
                ("GET /ws HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray()
            )
            return readHeaders(inp)
        }

        fun send(opcode: Int, payload: ByteArray, fin: Boolean = true, mask: Boolean = true) {
            val key = byteArrayOf(1, 2, 3, 4)
            val len = payload.size
            val head = mutableListOf<Byte>()
            head += ((if (fin) 0x80 else 0) or opcode).toByte()
            val m = if (mask) 0x80 else 0
            when {
                len <= 125 -> head += (m or len).toByte()
                len <= 0xFFFF -> { head += (m or 126).toByte(); head += (len ushr 8).toByte(); head += len.toByte() }
                else -> {
                    head += (m or 127).toByte()
                    for (s in 56 downTo 0 step 8) head += (len.toLong() ushr s).toByte()
                }
            }
            if (mask) key.forEach { head += it }
            val body = if (mask) ByteArray(len) { (payload[it].toInt() xor key[it % 4].toInt()).toByte() } else payload
            out.write(head.toByteArray() + body)
            out.flush()
        }

        fun sendMsg(m: ClientMessage) =
            send(Opcode.TEXT, json.encodeToString(ClientMessage.serializer(), m).toByteArray())

        /** Lee un frame del servidor: (opcode, payload). */
        fun readFrame(): Pair<Int, ByteArray> {
            val b0 = inp.readUnsignedByte()
            val b1 = inp.readUnsignedByte()
            assertEquals("el servidor no debe enmascarar", 0, b1 and 0x80)
            val len = when (val l = b1 and 0x7F) {
                126 -> inp.readUnsignedShort()
                127 -> inp.readLong().toInt()
                else -> l
            }
            return (b0 and 0x0F) to ByteArray(len).also { inp.readFully(it) }
        }

        fun readMsg(): ServerMessage {
            while (true) {
                val (op, payload) = readFrame()
                if (op == Opcode.TEXT) return json.decodeFromString(ServerMessage.serializer(), String(payload))
            }
        }

        /** Lee mensajes descartando los que no son de tipo [T] (p. ej. Lobby o Hand rezagados). */
        inline fun <reified T : ServerMessage> readUntil(): T {
            while (true) {
                val m = readMsg()
                if (m is T) return m
            }
        }

        fun join(name: String, role: Role = Role.PHONE, room: String = "mesa") =
            apply { handshake(); sendMsg(ClientMessage.Join(name, role, room)) }
    }

    private fun readHeaders(inp: InputStream): String {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) sb.append(inp.read().toChar())
        return sb.toString()
    }

    @Test
    fun plainHttpGets400() {
        val c = Client()
        c.out.write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
        assertTrue(readHeaders(c.inp).startsWith("HTTP/1.1 400"))
    }

    @Test
    fun handshakeReturnsRfcAccept() {
        val res = Client().handshake()
        assertTrue(res.startsWith("HTTP/1.1 101"))
        assertTrue(res.contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))
    }

    @Test
    fun pingIsAnsweredWithPongSamePayload() {
        val c = Client().apply { handshake() }
        c.send(Opcode.PING, "hola".toByteArray())
        val (op, payload) = c.readFrame()
        assertEquals(Opcode.PONG, op)
        assertEquals("hola", String(payload))
    }

    @Test
    fun fragmentedMessageIsReassembledAndJoinWorks() {
        val c = Client().apply { handshake() }
        val text = json.encodeToString(ClientMessage.serializer(), ClientMessage.Join("Ana", Role.PHONE, "sala1")).toByteArray()
        val a = text.size / 3
        c.send(Opcode.TEXT, text.copyOfRange(0, a), fin = false)
        c.send(Opcode.PING, ByteArray(0)) // un control puede intercalarse entre fragmentos
        c.send(Opcode.CONTINUATION, text.copyOfRange(a, 2 * a), fin = false)
        c.send(Opcode.CONTINUATION, text.copyOfRange(2 * a, text.size), fin = true)
        assertEquals(Opcode.PONG, c.readFrame().first)
        assertEquals(ServerMessage.Lobby(listOf("Ana")), c.readMsg())
    }

    @Test
    fun unmaskedFrameClosesWith1002() {
        val c = Client().apply { handshake() }
        c.send(Opcode.TEXT, "x".toByteArray(), mask = false)
        val (op, payload) = c.readFrame()
        assertEquals(Opcode.CLOSE, op)
        assertEquals(1002, ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF))
    }

    @Test
    fun oversizedMessageClosesWith1009() {
        val c = Client().apply { handshake() }
        // Cabecera de 64 bits que anuncia 70000 bytes (0x11170); el servidor debe cortar sin esperar el cuerpo.
        c.out.write(byteArrayOf(0x81.toByte(), (0x80 or 127).toByte(), 0, 0, 0, 0, 0, 1, 0x11, 0x70, 1, 2, 3, 4))
        val (op, payload) = c.readFrame()
        assertEquals(Opcode.CLOSE, op)
        assertEquals(1009, ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF))
    }

    @Test
    fun closeIsEchoed() {
        val c = Client().apply { handshake() }
        c.send(Opcode.CLOSE, byteArrayOf(0x03, 0xE8.toByte()))
        val (op, payload) = c.readFrame()
        assertEquals(Opcode.CLOSE, op)
        assertEquals(2, payload.size)
    }

    @Test
    fun lobbyRulesHostAndRoomIsolation() {
        val tv = Client().join("tv", Role.TV)
        assertEquals(ServerMessage.Lobby(emptyList()), tv.readMsg())

        val ana = Client().join("Ana")
        assertEquals(ServerMessage.Lobby(listOf("Ana")), ana.readMsg())
        assertEquals(ServerMessage.Lobby(listOf("Ana")), tv.readMsg())

        ana.sendMsg(ClientMessage.Start)
        assertEquals("Se necesitan al menos 2 jugadores", (ana.readMsg() as ServerMessage.Error).message)

        val beto = Client().join("Beto")
        assertEquals(ServerMessage.Lobby(listOf("Ana", "Beto")), beto.readMsg())

        // Nombre repetido (sin distinguir mayúsculas) → error; el socket sigue abierto.
        val dup = Client().join("ANA")
        assertEquals("Ese nombre ya está en uso", (dup.readMsg() as ServerMessage.Error).message)

        // Otra sala no se mezcla con "mesa".
        val zoe = Client().join("Zoe", room = "otra")
        assertEquals(ServerMessage.Lobby(listOf("Zoe")), zoe.readMsg())
    }

    @Test
    fun invalidJsonAndUnknownTypeGetErrorWithoutKillingTheConnection() {
        val c = Client().apply { handshake() }
        c.send(Opcode.TEXT, "esto no es json".toByteArray())
        assertEquals("Mensaje inválido", (c.readMsg() as ServerMessage.Error).message)
        c.send(Opcode.TEXT, """{"type":"nope"}""".toByteArray())
        assertEquals("Mensaje inválido", (c.readMsg() as ServerMessage.Error).message)
        c.sendMsg(ClientMessage.Draw)
        assertEquals("Primero debes enviar join", (c.readMsg() as ServerMessage.Error).message)
    }

    @Test
    fun threePhonesAndATvJoinStartAndPlayACard() {
        val tv = Client().join("tv", Role.TV)
        tv.readUntil<ServerMessage.Lobby>()
        val ana = Client().join("Ana")
        val beto = Client().join("Beto")
        val cris = Client().join("Cris")
        val phones = mapOf("Ana" to ana, "Beto" to beto, "Cris" to cris)
        (phones.values + tv).forEach { it.awaitLobby(3) }

        beto.sendMsg(ClientMessage.Start)
        assertTrue((beto.readUntil<ServerMessage.Error>()).message.contains("anfitrión"))

        ana.sendMsg(ClientMessage.Start)
        val hands = phones.mapValues { (_, c) -> c.readUntil<ServerMessage.Hand>() }
        hands.values.forEach { assertEquals(7, it.cards.size) }
        val states = phones.mapValues { (_, c) -> c.readUntil<ServerMessage.State>() }
        val state = states.getValue("Ana")
        assertEquals(listOf("Ana", "Beto", "Cris"), state.players.map { it.name })
        assertEquals("Ana", state.turn)
        assertEquals(108 - 21 - 1, state.deckCount)
        assertTrue(tv.readUntil<ServerMessage.State>().turn == "Ana") // la TV también recibe el estado

        ana.readUntil<ServerMessage.YourTurn>()

        // Ana juega una carta válida si la tiene; si no, roba. Ambas acciones deben avanzar el turno.
        val hand = hands.getValue("Ana").cards
        val playable = hand.firstOrNull {
            it.color == com.example.common.model.CardColor.WILD ||
                it.color == state.activeColor || it.value == state.topCard.value
        }
        if (playable != null) {
            val chosen = if (playable.color == com.example.common.model.CardColor.WILD)
                com.example.common.model.CardColor.RED else null
            ana.sendMsg(ClientMessage.Play(playable.id, chosen))
            val after = beto.readUntil<ServerMessage.State>()
            assertEquals(playable.id, after.topCard.id)
            assertTrue(after.turn != "Ana")
            assertEquals(6, after.players.first { it.name == "Ana" }.cardCount)
            outOfTurn(phones, after.turn)
        } else {
            ana.sendMsg(ClientMessage.Draw)
            val after = beto.readUntil<ServerMessage.State>()
            assertEquals("Beto", after.turn)
            assertEquals(8, after.players.first { it.name == "Ana" }.cardCount)
            outOfTurn(phones, after.turn)
        }
    }

    private fun Client.awaitLobby(size: Int) {
        while (readUntil<ServerMessage.Lobby>().players.size < size) Unit
    }

    /** Un jugador que no tiene el turno recibe error al intentar robar. */
    private fun outOfTurn(phones: Map<String, Client>, turn: String) {
        val (_, offender) = phones.entries.first { it.key != turn }
        offender.sendMsg(ClientMessage.Draw)
        assertEquals("No es tu turno", offender.readUntil<ServerMessage.Error>().message)
    }
}
