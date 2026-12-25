package com.myclinic.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import java.util.WeakHashMap

/**
 * Wrap any screen that shows patient or licence data in SecureScreen { ... }.
 * While it is visible, Android blocks screenshots and screen recording and
 * shows a blank preview in the recent-apps list (FLAG_SECURE).
 */
@Composable
actual fun SecureScreen(content: @Composable () -> Unit) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val window = activity?.window
        if (window != null && secureScreens.opened(window)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (window != null && secureScreens.closed(window)) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    content()
}

private val secureScreens = OpenScreens<Any>()

/**
 * Counts the protected screens of a window. While one replaces another, both
 * are open for a moment: the one that leaves must not end the protection.
 */
class OpenScreens<W : Any> {
    private val count = WeakHashMap<W, Int>()

    /** True for the first one. */
    fun opened(window: W): Boolean {
        val n = (count[window] ?: 0) + 1
        count[window] = n
        return n == 1
    }

    /** True when none is left. */
    fun closed(window: W): Boolean {
        val n = (count[window] ?: 1) - 1
        if (n > 0) count[window] = n else count.remove(window)
        return n <= 0
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
