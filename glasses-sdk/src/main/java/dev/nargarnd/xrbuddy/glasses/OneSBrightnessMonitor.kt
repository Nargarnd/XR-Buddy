package dev.nargarnd.xrbuddy.glasses

/**
 * One loop on the control worker, shared by the home card and the controls sheet.
 * Enqueue the next read only after this one returns. Never queue commands while connecting.
 */
class OneSBrightnessMonitor(
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val read: () -> Boolean,
) : Runnable {
    private val observers = mutableSetOf<Any>()
    val observed: Boolean get() = observers.isNotEmpty()
    private var connected = false
    private var scheduled: Long? = null
    private var misses = 0

    fun attach(owner: Any) {
        if (observers.add(owner) && observers.size == 1) schedule(0)
    }

    fun detach(owner: Any) {
        if (observers.remove(owner) && !observed) stop()
    }

    fun linkReady(ready: Boolean) {
        connected = ready
        if (ready) schedule(0) else stop()
    }

    /** Allow the glasses to apply the button press. A burst never pushes the first read back. */
    fun onKey() {
        if (misses == 0) schedule(KEY_DELAY_MS)
    }

    private fun stop() {
        if (scheduled != null) cancel(this)
        scheduled = null
        misses = 0
    }

    private fun schedule(delay: Long) {
        if (!observed || !connected) return
        scheduled?.let {
            if (it <= delay) return
            cancel(this)
        }
        scheduled = delay
        post(this, delay)
    }

    override fun run() {
        scheduled = null
        if (!observed || !connected) return
        misses = if (read()) 0 else (misses + 1).coerceAtMost(3)
        schedule(INTERVAL_MS shl misses)
    }

    private companion object {
        const val KEY_DELAY_MS = 40L
        const val INTERVAL_MS = 300L
    }
}
