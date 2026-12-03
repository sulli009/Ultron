package com.sohail.ultron

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * An invisible "trampoline": launched from the long-press shortcut on the app icon (and can be
 * launched from anywhere else). It calls Ultron for one command and closes itself immediately,
 * without ever showing a screen.
 */
class CallJarvisActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_CALL)
        try {
            if (JarvisService.running) startService(i) else startForegroundService(i)
        } catch (_: Exception) {
            startForegroundService(i)
        }
        finish()
    }
}
