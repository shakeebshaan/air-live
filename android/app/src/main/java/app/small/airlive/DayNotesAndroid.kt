package app.small.airlive

/**
 * 4.13 fork D, the Android glue: V10's day end moved, so the engine reads the last 30 days of Health Connect again (its
 * cached 30-day read dropped) and builds those days' lines with the new hours. Nothing happens before the engine started
 * (its first read then uses the new hour anyway).
 */
object NotesDroid {
    fun dayEndMoved() {
        try { Engine.peek()?.dayEndMoved() } catch (_: Exception) {}
    }
}
