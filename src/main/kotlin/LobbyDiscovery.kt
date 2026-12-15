import kotlinx.coroutines.*
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.UUID

// UDP sucht Lobbys im lokalen IPv4-Netz. Die Partie läuft weiterhin über TCP.
object LobbyDiscovery {
    private const val PREFIX = "LAN-LUDO/1 FIND "
    private const val LIMIT = 1200
    private val requestPattern = Regex("LAN-LUDO/1 FIND [0-9a-f-]{36}")

    private fun destinations(): Set<InetAddress> = buildSet {
        add(InetAddress.getByName("127.0.0.1"))
        try {
            for (nic in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!nic.isUp || nic.isLoopback || nic.isPointToPoint) continue
                nic.interfaceAddresses.mapNotNull { it.broadcast }.forEach { add(it) }
            }
        } catch (_: IOException) {
            // Der lokale Test bleibt auch ohne aktive Netzwerkkarte möglich.
        }
        if (size == 1) add(InetAddress.getByName("255.255.255.255"))
    }

    suspend fun advertise(
        socket: DatagramSocket,
        room: () -> LobbyInfo?,
    ) = withContext(Dispatchers.IO) {
        socket.soTimeout = 250
        val bytes = ByteArray(128)
        while (isActive && !socket.isClosed) {
            val packet = DatagramPacket(bytes, bytes.size)
            try {
                socket.receive(packet)
                if (packet.address !is Inet4Address || packet.port == 0) continue
                val request = String(bytes, 0, packet.length, Charsets.US_ASCII)
                if (!requestPattern.matches(request)) continue
                val reply = room()?.response(request)?.toByteArray() ?: continue
                if (reply.size <= LIMIT) socket.send(DatagramPacket(reply, reply.size, packet.socketAddress))
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                if (socket.isClosed) break
                delay(200)
            }
        }
    }

    suspend fun search(
        port: Int = DISCOVERY_PORT,
        targets: Set<InetAddress>? = null,
        durationMs: Int = 850,
    ): List<LobbyInfo> = withContext(Dispatchers.IO) {
        val request = PREFIX + UUID.randomUUID()
        val data = request.toByteArray()
        val rooms = linkedMapOf<String, LobbyInfo>()
        val addresses = targets ?: destinations()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            var sent = false
            for (address in addresses) {
                try {
                    socket.send(DatagramPacket(data, data.size, address, port))
                    sent = true
                } catch (_: IOException) {
                    // Andere Schnittstellen können trotzdem funktionieren.
                }
            }
            if (!sent) throw IOException("Die LAN-Suche konnte nicht gestartet werden.")
            val end = System.nanoTime() + durationMs * 1_000_000L
            val bytes = ByteArray(LIMIT + 1)
            while (isActive) {
                val left = (end - System.nanoTime()) / 1_000_000L
                if (left <= 0) break
                socket.soTimeout = minOf(left, 150L).toInt()
                val packet = DatagramPacket(bytes, bytes.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                if (packet.port != port || packet.address !is Inet4Address || packet.length > LIMIT) continue
                val room = LobbyInfo.parse(String(bytes, 0, packet.length, Charsets.UTF_8),
                    request, packet.address.hostAddress) ?: continue
                rooms.putIfAbsent(room.id, room)
            }
        }
        rooms.values.sortedWith(compareBy({ it.name.lowercase() }, { it.code }))
    }
}
