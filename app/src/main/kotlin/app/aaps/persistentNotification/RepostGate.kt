package app.aaps.persistentNotification

/**
 * Skips re-posting the ongoing notification when nothing it shows has changed (#5246). Each post
 * makes SystemUI parse and lay it out again, and on Samsung redraws the Now Bar.
 *
 * Skipping is only safe while the notification is still shown: since Android 14 the user can swipe
 * a foreground-service notification away, and a skip would then leave it gone until the content
 * changed. The collectors run concurrently; a lost race costs one extra post, never a missed one.
 */
internal class RepostGate {

    @Volatile private var lastPosted: String? = null

    fun shouldPost(content: String, isShown: Boolean): Boolean = !isShown || content != lastPosted

    fun posted(content: String) {
        lastPosted = content
    }

    fun reset() {
        lastPosted = null
    }
}
