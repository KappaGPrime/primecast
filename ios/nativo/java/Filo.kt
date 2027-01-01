package kotlin.concurrent
fun thread(start: Boolean = true, isDaemon: Boolean = false, name: String? = null, priority: Int = -1, block: () -> Unit): Thread { val t = Thread(Runnable { block() }, name); if (priority > 0) t.priority = priority; if (start) t.start(); return t }
