package timber.log

/**
 * Air Live's stand-in for the Timber logging library that the Golden Gate bindings call. Air Live starts Golden Gate
 * with logging off (GoldenGate.init(loggingEnabled = false)), so every message is dropped and the app needs no
 * logging library (Timber's own lint check also crashes on this Android Gradle plugin).
 */
@Suppress("UNUSED_PARAMETER", "unused")
object Timber {
    fun d(message: String?, vararg args: Any?) {}
    fun i(message: String?, vararg args: Any?) {}
    fun w(message: String?, vararg args: Any?) {}
    fun e(message: String?, vararg args: Any?) {}
    fun e(t: Throwable?) {}
    fun e(t: Throwable?, message: String?, vararg args: Any?) {}
    fun tag(tag: String): Tree = Tree

    object Tree {
        fun d(message: String?, vararg args: Any?) {}
        fun log(priority: Int, message: String?, vararg args: Any?) {}
    }
}
