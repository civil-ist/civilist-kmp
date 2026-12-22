package mobi.giza.compose.ui.composable.widgets

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun KeepOffScreenCaptures() {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity) {
        SecureWindowCount.acquire(activity)
        onDispose { SecureWindowCount.release(activity) }
    }
}

/**
 * How many composables want the window secure. Counted, because two of them can overlap -- the
 * notes room leaving as another screen showing notes arrives -- and the first to leave must not
 * clear the flag from under the second.
 */
private object SecureWindowCount {
    private val counts = mutableMapOf<Activity, Int>()

    fun acquire(activity: Activity) {
        val count = counts.getOrElse(activity) { 0 }
        if (count == 0) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        counts[activity] = count + 1
    }

    fun release(activity: Activity) {
        val count = (counts[activity] ?: return) - 1
        if (count <= 0) {
            counts.remove(activity)
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            counts[activity] = count
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
