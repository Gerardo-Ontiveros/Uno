# Servidor Uno (WebSocket)

Servidor de la Práctica 2: teléfonos → **servidor** → TV. Kotlin/JVM puro. El WebSocket (RFC 6455)
está hecho a mano sobre `java.net.ServerSocket`, sin ninguna librería de red. Comparte el contrato
con las apps a través del módulo `:protocol`.

## Correrlo en local

```bash
./gradlew :server:run                       # puerto 8080
PORT=9000 ./gradlew :server:run             # otro puerto (Linux/macOS/Git Bash)
$env:PORT = 9000; .\gradlew.bat :server:run # PowerShell
```

Escucha en `0.0.0.0` y lee el puerto de la variable de entorno `PORT` (por defecto 8080).
Necesita JDK 11 o superior.

## Probarlo

Tests (handshake, frames, motor del juego y una integración con clientes `Socket` crudos):

```bash
./gradlew :server:test
```

A mano, con el servidor corriendo:

```bash
curl -i http://localhost:8080/                      # → 400 Bad Request (no es WebSocket)

curl -i -H "Connection: Upgrade" -H "Upgrade: websocket" \
     -H "Sec-WebSocket-Version: 13" \
     -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==" http://localhost:8080/
# → 101 Switching Protocols + Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=
```

Con un cliente WebSocket real (p. ej. `npx wscat -c ws://localhost:8080`):

```json
{"type":"join","name":"Ana","role":"phone","room":"mesa"}
{"type":"start"}
{"type":"play","cardId":"c12","chosenColor":"R"}
{"type":"draw"}
{"type":"uno"}
```

## Protocolo

Mensajes JSON con el discriminador `"type"` (ver `protocol/.../Messages.kt`).

- **Salas:** `join` lleva un `room` opcional (por defecto `"default"`). Teléfonos y TVs con el mismo
  código comparten partida; salas distintas no se mezclan. Puede haber varias TVs por sala.
- **Cliente → servidor:** `join`, `start`, `play`, `draw`, `uno`.
- **Servidor → cliente:** `lobby`, `state`, `hand`, `yourTurn`, `error`, `gameOver`.
  `turn` y `winner` llevan el **nombre** del jugador.
- JSON inválido o `type` desconocido → `error` a ese cliente; la conexión sigue abierta.

### Reglas del juego

- 2 a 10 jugadores (`MIN_PLAYERS` / `MAX_PLAYERS` en `Game.kt`). El **primer teléfono** en entrar es el
  anfitrión y es el único que puede mandar `start`. Si el anfitrión se va del lobby, lo es el siguiente.
- Nombres únicos (sin distinguir mayúsculas), 1 a 16 caracteres. Sala llena → `error` y se cierra la conexión.
- Una carta es válida si coincide en color con el color activo, en valor con la carta de arriba, o es
  comodín. Los comodines necesitan `chosenColor` en R/G/B/Y. Sin acumular +2/+4.
- `draw`: roba 1 carta y el turno pasa solo.
- `uno`: hay que mandarlo **teniendo 2 cartas**, antes de jugar la penúltima. Si te quedas con 1 sin
  haberlo dicho, robas 2 de castigo (y recibes un `error` informativo).
- Jugada inválida o fuera de turno → `error` y, si era su turno, se reenvía `yourTurn`.
- Desconexión en partida: al jugador caído se le saltan los turnos; tras 3 turnos saltados se elimina
  y sus cartas vuelven al fondo del mazo. Si reconecta con el mismo nombre antes, recupera su mano.
  Si queda un solo jugador, gana. Si se caen todos los teléfonos, la partida se disuelve.
- Al terminar (`gameOver`) la sala vuelve al lobby con los mismos jugadores.

## Imagen de Docker

La imagen **no compila**: solo copia lo que genera Gradle (el proyecto tiene módulos Android y
compilar dentro de Docker pediría el Android SDK).

```bash
./gradlew :server:installDist                 # genera server/build/install/server
docker build -t uno-server server/            # o: docker compose -f server/docker-compose.yml build
docker compose -f server/docker-compose.yml up -d
```

`docker-compose.yml` no publica puertos al host: el servicio solo es alcanzable desde la red de Docker.

## Cloudflare Tunnel

Detrás de `cloudflared`, apunta un hostname público al servicio por su nombre en la red de Docker:

```
uno.<dominio>  →  http://uno-server:8080
```

`cloudflared` debe estar en la misma red de Docker que `uno-server` (ver el comentario al final del
compose). Los clientes se conectan con **`wss://uno.<dominio>`** (Cloudflare termina el TLS; el
servidor habla `ws://` en claro dentro de la red).

Cloudflare corta los WebSocket inactivos tras ~100 s. El servidor manda un `ping` a cada cliente cada
30 s, y cierra las conexiones que llevan más de 75 s sin responder.

## Estructura

| Archivo | Responsabilidad |
|---|---|
| `Main.kt` | Lee `PORT` y arranca el servidor. |
| `ServerJson.kt` | Inverso de `GameJson`: decodifica `ClientMessage`, codifica `ServerMessage`. |
| `ws/Handshake.kt` | Handshake HTTP → WebSocket (`101` / `400` / `426`). |
| `ws/Frame.kt` | Opcodes, `FrameReader` (frames del cliente) y `FrameWriter` (frames del servidor). |
| `ws/WebSocketConnection.kt` | Una conexión: reensambla fragmentos, ping/pong/close, escritura sincronizada. |
| `net/GameServer.kt` | `ServerSocket`, hilos lectores, hilo de juego, heartbeat de pings. |
| `net/ServerEvent.kt` | Eventos que pasan de los hilos lectores al hilo de juego. |
| `game/Deck.kt`, `game/Game.kt` | Mazo y reglas del Uno (lógica pura, sin sockets). |
| `game/Room.kt`, `game/RoomManager.kt` | Lobby, anfitrión, difusión de mensajes y enrutado a la sala. |

## Limitaciones conocidas

- Cada `send()` escribe directo al socket (sincronizado). Un cliente con la red congelada podría
  retrasar al hilo de juego hasta que TCP expire; el heartbeat limpia a los muertos.
- No hay autenticación: cualquiera que conozca el nombre de un jugador caído puede reconectarse como él.
