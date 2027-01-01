package java.util.concurrent.locks
import java.util.concurrent.TimeUnit
class ReentrantLock { private val m = Monitor(); fun lock() = m.lock(); fun unlock() = m.unlock(); fun tryLock() = m.tryLock(); fun newCondition() = Condition(m) }
class Condition(private val m: Monitor) { fun await() { m.attendi(0) }; fun await(t: Long, u: TimeUnit): Boolean = m.attendi(maxOf(1, u.toMillis(t))); fun signal() = m.sveglia(); fun signalAll() = m.sveglia() }
