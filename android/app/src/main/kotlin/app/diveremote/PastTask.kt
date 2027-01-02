package app.diveremote

import java.util.UUID
import kotlinx.serialization.Serializable

/** A finished task, kept on the phone after the Mac forgets it. */
@Serializable
data class PastTask(
    val goal: String,
    val success: Boolean,
    val summary: String,
    /** When this phone heard it was over. The Mac doesn't say when that was. */
    val seen: Long,
    /** False when the phone wasn't following along, so the task may have ended well before `seen`. */
    val watched: Boolean,
    /** The certificate or address it came from. */
    val mac: String,
    val macName: String,
    /** The Mac's own number for it, for as long as the Mac lists it. The numbers start over when BUA Dive restarts. */
    val run: Int? = null,
    val id: String = UUID.randomUUID().toString(),
)

/** Newest first. `done` is everything the Mac still remembers, so most of it is usually here already. */
fun List<PastTask>.adding(done: List<FinishedTask>, pairing: Pairing, watched: Boolean, now: Long = System.currentTimeMillis()): List<PastTask> {
    val mac = pairing.address?.fingerprint ?: pairing.url
    fun same(old: PastTask, task: FinishedTask) =
        old.mac == mac && old.run == task.id && old.goal == task.goal && old.success == task.success && old.summary == task.summary
    val new = done.filter { task -> none { same(it, task) } }
        .map { PastTask(it.goal, it.success, it.summary, now, watched, mac, pairing.macName, it.id) }
    val old = map { old -> if (old.mac == mac && old.run != null && done.none { same(old, it) }) old.copy(run = null) else old }
    return (new + old).take(100)
}
