@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID

private const val LOOP = "127.0.0.1"
private val local = setOf(InetAddress.getByName(LOOP))

private suspend fun until(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(15) }
}

private suspend fun reject(reason: String, request: suspend () -> Unit) {
    try {
        request()
        error("Keine Ablehnung für $reason")
    } catch (e: JoinError) {
        check(e.message.orEmpty().contains(reason)) { e.message.orEmpty() }
    }
}

private fun verifyMessages() {
    val room = LobbyInfo(UUID.randomUUID().toString(), "SWE", "Alex", 2, 4, true, false, 9002)
    val raw = room.response("Anfrage")
    check(LobbyInfo.parse(raw, "Anfrage", LOOP) == room.copy(address = LOOP))
    check(LobbyInfo.parse(raw, "Fremde Anfrage", LOOP) == null)
    check(LobbyInfo.parse("{}", "Anfrage", LOOP) == null)
    check(LobbyInfo.parse("kein JSON", "Anfrage", LOOP) == null)
    check(LobbyInfo.parse(room.copy(count=6).response("A"), "A", LOOP) == null)
    check(!raw.contains("address") && !raw.contains("password") && !raw.contains("proof"))
    check(room.matches(" swe ") && room.matches("Alex") && room.matches(room.code.lowercase()))
    check(!room.matches("andere Gruppe"))
    check(room.copy(id = UUID.randomUUID().toString()).id != room.id)
    val gate = LobbyAccess("Nur im Test")
    val nonce = UUID.randomUUID().toString()
    val reply = LobbyAccess.proof("Nur im Test", gate.id, nonce, 11)
    check(gate.accepts(nonce, 11, reply))
    check(!gate.accepts(nonce, 12, reply))
    check(!gate.accepts(UUID.randomUUID().toString(), 11, reply))
    println("OK Suchfilter, Protokoll, Kurzcode und einmaliger Passwortnachweis")
}

private suspend fun checkLobby() = coroutineScope {
    val tcp = ServerSocket(0).use { it.localPort }
    val udp = DatagramSocket(0).use { it.localPort }
    val secret = "Nur im Test"
    val lobby = LobbyOptions("SWE-Gruppe", 2, false, LobbyAccess(secret))
    val game = Game(lobby=lobby)
    val ready = CompletableDeferred<Unit>()
    val server = launch(Dispatchers.IO) { game.runServer(tcp, ready, udp) }
    val clients = mutableListOf<GameClient>()
    fun client() = GameClient(LOOP, tcp).also { clients.add(it) }
    suspend fun find() = LobbyDiscovery.search(udp, local, 180)
    try {
        ready.await()
        check(find().isEmpty())
        val host = client()
        host.connect("Alex", password = secret)
        val room = find().single()
        check(room.count == 1 && room.capacity == 2 && room.host == "Alex" && room.locked)
        check(room.id == host.state.value.lobbyId && room.address == LOOP && room.port == tcp)
        check(room.canJoin && room.status == "Privat" && host.state.value.hostId == host.myId)
        check(!room.response("test").contains(secret))
        println("OK UDP-Suche auf Loopback und TCP-Beitritt des Hosts")
        reject("existiert nicht") { client().connect("Gast", expectedRoom = UUID.randomUUID().toString()) }
        reject("brauchst") { client().connect("Gast") }
        val denied = client()
        reject("Falsches Passwort") { denied.connect("Gast", password = "falsch") }
        check(denied.state.value.lobbyPlayers.isEmpty() && host.state.value.lobbyPlayers.size == 1)
        host.startGame()
        until { host.state.value.logs.any { "fehlen" in it } }
        check(host.state.value.inLobby)
        println("OK veraltete ID, Passwort fehlt oder falsch, Warten ohne Bots")
        val applicants = listOf(client(), client())
        val results = applicants.mapIndexed { i,c ->
            async {
                try {
                    c.connect("Gast $i", room.address, secret, room.id)
                    true
                } catch (e: JoinError) {
                    check(e.message.orEmpty().contains("voll"))
                    false
                }
            }
        }.awaitAll()
        check(results.count { it } == 1)
        val guest = applicants[results.indexOf(true)]
        until { host.state.value.lobbyPlayers.size == 2 }
        val players = host.state.value.lobbyPlayers
        check(players == guest.state.value.lobbyPlayers && players.map { it.id }.distinct().size == 2)
        val full = find().single()
        check(!full.canJoin && full.status == "Voll")
        println("OK letzter Platz bei gleichzeitigem Beitritt und volle Lobby")
        guest.setPlayerCount(9)
        guest.startGame()
        delay(100)
        check(host.state.value.inLobby && host.state.value.maxPlayers == 2)
        guest.close()
        until { host.state.value.lobbyPlayers.size == 1 }
        check(find().single().canJoin)
        val manual = client()
        manual.connect("Mira", LOOP, secret)
        until { host.state.value.lobbyPlayers.size == 2 }
        println("OK Hostrechte, Platzfreigabe und manueller IP-Beitritt")
        host.startGame()
        until { host.state.value.snapshot != null && manual.state.value.snapshot != null }
        check(host.state.value.snapshot == manual.state.value.snapshot)
        check(find().single().let { it.playing && !it.canJoin })
        reject("läuft") { client().connect("Spät", password = secret) }
        println("OK Spielstart, identischer Spielstand und Sperre nach Spielbeginn")
    } finally {
        clients.forEach { it.close() }
        server.cancelAndJoin()
    }
    check(find().isEmpty())
    println("OK geschlossene Lobby verschwindet")
    DatagramSocket(udp).use {
        val other = Game(lobby = LobbyOptions("Direkt", 2))
        val bound = CompletableDeferred<Unit>()
        val next = launch(Dispatchers.IO) { other.runServer(tcp, bound, udp) }
        val direct = client()
        try {
            bound.await()
            direct.connect("Host")
            check(!direct.state.value.discoverable)
            check(direct.state.value.lobbyName == "Direkt")
            println("OK offene Lobby ohne Passwort")
        } finally {
            direct.close()
            next.cancelAndJoin()
        }
    }
    println("OK erneuter Start auf gleichem TCP-Port und IP-Beitritt bei belegtem UDP-Port")
}

private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
    yield(this@descendants)
    for (child in children) yieldAll(child.descendants())
}

private suspend fun checkWindow() = coroutineScope {
    val tcp = ServerSocket(0).use { it.localPort }
    val udp = DatagramSocket(0).use { it.localPort }
    val ready = CompletableDeferred<Unit>()
    val game = Game(lobby = LobbyOptions("SWE-Gruppe", 3, false))
    val host = GameClient(LOOP, tcp)
    val server = launch(Dispatchers.IO) { game.runServer(tcp, ready, udp) }
    ready.await()
    host.connect("Alex")
    val scene = ImageComposeScene(1000, 740, Density(1f)) {
        MaterialTheme { Surface { LobbyApp { LobbyDiscovery.search(udp, local, 180) } } }
    }
    fun frame(file: String? = null) {
        scene.render().use { img ->
            if (file != null) {
                val dir = File("build/lobby/bilder").apply { mkdirs() }
                File(dir, "$file.png").writeBytes(img.encodeToData()!!.bytes)
            }
        }
    }
    suspend fun click(text: String, file: String) {
        repeat(130) {
            frame()
            val entry = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants().toList() }
                .firstOrNull {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == text } == true &&
                        !it.config.contains(SemanticsProperties.Disabled)
                }
            if (entry != null) {
                frame(file)
                val center=entry.boundsInRoot.center
                scene.sendPointerEvent(PointerEventType.Press,center)
                frame()
                scene.sendPointerEvent(PointerEventType.Release,center)
                frame()
                return
            }
            delay(20)
        }
        error("Schaltfläche fehlt: $text")
    }
    try {
        click("Lobby öffnen","Erstellen")
        click("Lobby schließen","Lobby")
        click("Mit IP verbinden","Start")
        frame("IP")
        click("Lobby suchen", "IP")
        click("Beitreten", "Suche")
        until { host.state.value.lobbyPlayers.size == 2 }
        click("Verlassen", "Gast")
        until { host.state.value.lobbyPlayers.size == 1 }
        println("OK Compose-Fenster mit Erstellen, Schließen, Suche, Beitritt und Verlassen")
    } finally {
        scene.close()
        host.close()
        server.cancelAndJoin()
    }
}

fun main(args: Array<String>) = runBlocking {
    verifyMessages()
    checkLobby()
    if ("--ui" in args) checkWindow()
}
