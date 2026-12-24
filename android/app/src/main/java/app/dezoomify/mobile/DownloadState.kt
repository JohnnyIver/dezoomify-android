package app.dezoomify.mobile

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

enum class Phase { IDLE, RUNNING, COPYING }

data class DownloadState(
    val phase: Phase = Phase.IDLE,
    val url: String? = null,
    val message: String = "",
    /** 0..100, or -1 when the length of the work is not known yet. */
    val percent: Int = -1,
    val queued: Int = 0,
    val history: List<String> = emptyList(),
    /** Bumped each time a job ends, so the UI can refresh the folder size. */
    val finished: Int = 0,
)

/** Process-wide state shared by [DownloadService] (writer) and [MainActivity] (reader). */
object DownloadBus {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(DownloadState) -> Unit>()

    @Volatile
    var state = DownloadState()
        private set

    @Synchronized
    fun update(change: (DownloadState) -> DownloadState) {
        state = change(state)
        val snapshot = state
        main.post { listeners.forEach { it(snapshot) } }
    }

    fun addListener(listener: (DownloadState) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (DownloadState) -> Unit) {
        listeners -= listener
    }
}
