package com.sohail.ultron

/** What Ultron is doing right now, read by the animated orb on the main screen. */
object JarvisState {
    /** off, idle, listening, thinking or speaking */
    @Volatile
    var mode = "off"

    /** Live words on the floating orb: what you are saying (as you speak) or what Ultron is saying. */
    @Volatile
    var caption = ""

    /** What Ultron is busy with right now (shown in the chat's "..." bubble), e.g. "Schedule bana raha hoon". */
    @Volatile
    var progress = ""

    /** Microphone loudness while listening, 0..1. */
    @Volatile
    var level = 0f
}
