package jp.shirube

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Passwords are kept as salted PBKDF2 hashes, sessions as hashes of a random token. */
object Secrets {
    private const val ROUNDS = 210_000
    private val random = SecureRandom()
    private val base64 = Base64.getUrlEncoder().withoutPadding()

    private fun derive(password: String, salt: ByteArray, rounds: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(PBEKeySpec(password.toCharArray(), salt, rounds, 256)).encoded

    fun hash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        return "$ROUNDS:${base64.encodeToString(salt)}:${base64.encodeToString(derive(password, salt, ROUNDS))}"
    }

    fun matches(password: String, stored: String): Boolean {
        val (rounds, salt, hash) = stored.split(":")
        val decoder = Base64.getUrlDecoder()
        return MessageDigest.isEqual(derive(password, decoder.decode(salt), rounds.toInt()), decoder.decode(hash))
    }

    fun token(): String = base64.encodeToString(ByteArray(32).also(random::nextBytes))
    fun digest(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
}

/** Slows down guessing: after five wrong passwords a login waits a minute. */
class Attempts(private val clock: () -> Long = System::currentTimeMillis) {
    private class Entry(var count: Int, var until: Long)
    private val entries = HashMap<String, Entry>()

    @Synchronized fun blocked(login: String): Boolean = entries[login]?.let { it.count >= 5 && it.until > clock() } ?: false
    @Synchronized fun failed(login: String) {
        if (entries.size > 1000) entries.values.removeIf { it.until <= clock() }
        val e = entries.getOrPut(login) { Entry(0, 0) }
        if (e.until <= clock()) e.count = 0
        e.count++; e.until = clock() + 60_000
    }
    @Synchronized fun succeeded(login: String) { entries.remove(login) }
}

/** What each role may do. The server decides; the screen only hides what would be refused. */
enum class Right(val label: String, vararg val roles: String) {
    SITUATION("体制の変更", "command"),
    DRILL("訓練の操作", "command"),
    AREA("避難情報の発令", "command"),
    SHELTER("避難所の登録・更新", "command", "shelter"),
    CLOSURE("通行規制の登録・解除", "command", "road", "police"),
    INCIDENT("事案の登録・更新", "command", "fire", "police"),
    DISPATCH("隊の出動", "command", "fire", "police", "road"),
    REPORT("被害報告", "command", "fire", "police", "shelter", "road", "field"),
    BULLETIN("情報共有", "command", "fire", "police", "shelter", "road", "field");

    fun check(user: User) { if (user.role !in roles) throw Refused(403, "$label の権限がありません") }
}
