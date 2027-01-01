package org.androidaudioplugin.soundpack.host.ui

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.*
import android.view.SurfaceControlViewHost
import android.widget.FrameLayout
import android.window.InputTransferToken
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.*
import androidx.savedstate.*
import org.androidaudioplugin.soundpack.SoundpackV2.Panel as P
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.ui.SoundpackTheme

/** Optional component. Sessions are addressed by the client's reply binder, never a global ID. */
@android.annotation.TargetApi(30)
class ManagementViewService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val sessions = mutableMapOf<IBinder, Session>()
    private var nextRequest = 0
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { message ->
        val client = message.replyTo ?: return@Handler true
        val previous = sessions[client.binder]
        try {
            val data = message.data
            val id = data.getLong(P.SESSION)
            val width = data.getInt(P.WIDTH)
            val height = data.getInt(P.HEIGHT)
            if (message.what == P.CLOSE) {
                if (previous?.id == id) previous.close()
            } else if (width in 1..8192 && height in 1..8192) {
                when (message.what) {
                    P.CONNECT -> {
                        previous?.close()
                        val session = Session(client, id)
                        sessions[client.binder] = session
                        client.binder.linkToDeath(session, 0)
                        session.attach(data, width, height)
                    }
                    P.RESIZE -> if (previous?.id == id) previous.resize(width, height)
                }
            }
        } catch (error: Exception) {
            android.util.Log.w("SoundpackPanel", "Cannot attach panel", error)
            sessions[client.binder]?.close()
        }
        true
    })

    override fun onBind(intent: Intent): IBinder? = if (Build.VERSION.SDK_INT >= 30) inbox.binder else null
    override fun onDestroy() {
        sessions.values.toList().forEach { it.close() }
        super.onDestroy()
    }

    private inner class Session(val client: Messenger, val id: Long) :
        SavedStateRegistryOwner, ViewModelStoreOwner, IBinder.DeathRecipient {
        override val lifecycle = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
        override val viewModelStore = ViewModelStore()
        private var host: SurfaceControlViewHost? = null
        private var compose: ComposeView? = null

        private fun send(code: Int, payload: Bundle.() -> Unit = {}) {
            try {
                client.send(Message.obtain(null, code).apply {
                    data = Bundle().apply { putLong(P.SESSION, id); payload() }
                })
            } catch (_: RemoteException) { close() }
        }

        @Suppress("DEPRECATION")
        fun attach(data: Bundle, width: Int, height: Int) {
            val display = requireNotNull(getSystemService(DisplayManager::class.java).getDisplay(data.getInt(P.DISPLAY)))
            val window = createDisplayContext(display)
            val input = if (Build.VERSION.SDK_INT >= 35) data.getParcelable(P.INPUT, InputTransferToken::class.java) else null
            val surface = if (Build.VERSION.SDK_INT >= 35 && input != null)
                SurfaceControlViewHost(window, display, input)
            else SurfaceControlViewHost(window, display, requireNotNull(data.getBinder(P.TOKEN)))
            host = surface
            controller.performRestore(null)
            lifecycle.currentState = Lifecycle.State.RESUMED
            val view = ComposeView(window)
            compose = view
            view.setContent {
                SoundpackTheme {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        FolderPanel(FolderRegistry.get(this@ManagementViewService)) { intent ->
                            val action = PendingIntent.getActivity(this@ManagementViewService, ++nextRequest, intent,
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
                            send(P.FOREGROUND) { putParcelable(P.REQUEST, action) }
                        }
                    }
                }
            }
            val frame = object : FrameLayout(window) {
                override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                    if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN && !hasWindowFocus()) send(P.FOCUS)
                    return super.dispatchTouchEvent(event)
                }
            }
            frame.setViewTreeLifecycleOwner(this)
            frame.setViewTreeSavedStateRegistryOwner(this)
            frame.setViewTreeViewModelStoreOwner(this)
            frame.addView(view)
            if (Build.VERSION.SDK_INT >= 37) surface.setView(frame, SurfaceControlViewHost.LayoutParams(width, height, true))
            else surface.setView(frame, width, height)
            val pkg = requireNotNull(surface.surfacePackage)
            try { send(P.ATTACHED) { putParcelable(P.SURFACE, pkg) } }
            finally { if (client.binder !is Binder) pkg.release() }
        }

        fun resize(width: Int, height: Int) {
            if (Build.VERSION.SDK_INT >= 37) host?.relayout(SurfaceControlViewHost.LayoutParams(width, height, true))
            else host?.relayout(width, height)
        }

        override fun binderDied() { main.post { close() } }

        fun close() {
            if (sessions[client.binder] !== this) return
            sessions.remove(client.binder)
            runCatching { client.binder.unlinkToDeath(this, 0) }
            compose?.disposeComposition()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) lifecycle.currentState = Lifecycle.State.DESTROYED
            viewModelStore.clear()
            host?.release()
            host = null
        }
    }
}
