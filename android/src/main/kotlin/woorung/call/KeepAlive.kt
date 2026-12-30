package woorung.call

/**
 * Written for this public copy. The app this code comes from keeps a foreground service running while a voice
 * conversation goes on and lets it end after a minute with no speech in either direction. The recognizer and the voices
 * call [touch] whenever the user or the app speaks; set [onTouch] to whatever keeps your own conversation alive, or
 * leave it empty.
 */
object KeepAlive {
    @Volatile var onTouch: (() -> Unit)? = null

    fun touch() {
        try { onTouch?.invoke() } catch (_: Throwable) { /* a hook's fault never touches the call */ }
    }
}
