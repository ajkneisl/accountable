package user

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.slf4j.LoggerFactory

/**
 * Keeps [Users.lastActiveAt] roughly current. Every request from a person's own session calls
 * [touch], but it only writes once per [INTERVAL_MS] per person, so activity costs a write every
 * quarter hour at most rather than one per request.
 */
object Activity {
    private val log = LoggerFactory.getLogger(Activity::class.java)

    const val INTERVAL_MS: Long = 15L * 60 * 1000

    /** When each person's activity was last written, by this server. */
    private val written = ConcurrentHashMap<UUID, Long>()

    /** Note that [userID] is active now. A failure is only logged: it must never fail a request. */
    suspend fun touch(userID: UUID, now: Long = System.currentTimeMillis()) {
        var due = false
        written.compute(userID) { _, last ->
            if (last == null || now - last >= INTERVAL_MS) {
                due = true
                now
            } else {
                last
            }
        }
        if (!due) return
        withContext(Dispatchers.IO) {
            runCatching {
                    transaction { Users.update({ Users.id eq userID }) { it[lastActiveAt] = now } }
                }
                .onFailure { log.warn("Couldn't record activity for {}", userID, it) }
        }
    }

    /** Forget what's been written; for tests. */
    internal fun reset() = written.clear()
}
