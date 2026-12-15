import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// Jede TCP-Verbindung erhält eine eigene Aufgabe. Das Passwort bleibt lokal.
class LobbyAccess(password: String) {
    val id: String = UUID.randomUUID().toString()
    private val key = password.takeIf { it.isNotEmpty() }?.let { derive(it, id) }
    val locked get() = key != null

    fun accepts(nonce: String, playerId: Int, reply: String): Boolean {
        val secret = key ?: return true
        val expected = sign(secret, id, nonce, playerId)
        return MessageDigest.isEqual(expected.toByteArray(), reply.toByteArray())
    }

    companion object {
        private fun derive(password: String, id: String): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), id.toByteArray(), 210_000, 256)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }

        private fun sign(key: ByteArray, id: String, nonce: String, playerId: Int): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return HexFormat.of().formatHex(mac.doFinal("LAN-LUDO/1|$id|$nonce|$playerId".toByteArray()))
        }

        fun proof(password: String, id: String, nonce: String, playerId: Int): String {
            require(UUID.fromString(id).toString()==id && UUID.fromString(nonce).toString()==nonce)
            return sign(derive(password, id), id, nonce, playerId)
        }
    }
}
