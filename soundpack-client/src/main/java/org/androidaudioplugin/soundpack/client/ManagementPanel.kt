package org.androidaudioplugin.soundpack.client

import android.app.*
import android.content.*
import android.os.*
import android.view.*
import org.androidaudioplugin.soundpack.SoundpackV2.Panel as P

/** Resolve on an IO thread. Only the selected authority's owner may supply its UI. */
class ManagementTarget private constructor(val service: ComponentName?, val activity: ComponentName?) {
    fun launch(host: Activity) {
        host.startActivity(Intent().setComponent(requireNotNull(activity)))
    }

    companion object {
        @Suppress("DEPRECATION")
        fun resolve(context: Context, source: SoundpackBrowser.Source): ManagementTarget? {
            if (source.legacy != null) return null
            val pm = context.packageManager
            val owner = pm.resolveContentProvider(source.authority, 0)?.packageName ?: return null
            require(owner == source.endpoint.packageName)
            val info = SoundpackBrowser(context).info(source)
            fun component(key: String) = info.getString(key)?.let(ComponentName::unflattenFromString)
                ?.takeIf { it.packageName == owner }
            val service = component(P.SERVICE)?.takeIf {
                Build.VERSION.SDK_INT >= 30 && pm.resolveService(Intent().setComponent(it), 0)
                    ?.serviceInfo?.let { s -> s.exported || owner == context.packageName } == true
            }
            val activity = component(P.ACTIVITY)?.takeIf {
                pm.resolveActivity(Intent().setComponent(it), 0)
                    ?.activityInfo?.let { a -> a.exported || owner == context.packageName } == true
            }
            return if (service != null || activity != null) ManagementTarget(service, activity) else null
        }
    }
}

/** Place in an activity's view hierarchy. Surface lifetime controls the explicit binding. */
@android.annotation.TargetApi(30)
class ManagementPanel(private val activity: Activity, target: ManagementTarget,
                      private val unavailable: () -> Unit) : SurfaceView(activity), SurfaceHolder.Callback {
    private val service = requireNotNull(target.service)
    private var peer: Messenger? = null
    private var bound = false
    private var session = 0L
    private var ready = false
    // A focusable embedded window takes input focus away from the activity window.
    // Track pause separately so that a covered or paused host cannot delegate a launch.
    private var paused = false
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPaused(activity: Activity) { paused = true }
        override fun onActivityResumed(activity: Activity) { paused = false }
        override fun onActivityCreated(activity: Activity, state: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    private fun canLaunch() = !paused && !activity.isFinishing && !activity.isDestroyed &&
        isShown && windowVisibility == VISIBLE && (activity.hasWindowFocus() || isFocused)

    private val timeout = Runnable { if (!ready && bound) unavailable() }

    init {
        isFocusableInTouchMode = true
        setZOrderOnTop(true)
        holder.addCallback(this)
    }

    @Suppress("DEPRECATION")
    private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
        val data = message.data
        val current = bound && peer != null && session == data.getLong(P.SESSION)
        when (message.what) {
            P.ATTACHED -> data.getParcelable<SurfaceControlViewHost.SurfacePackage>(P.SURFACE)?.let {
                if (!current || ready) it.release() else {
                    requestFocus()
                    setChildSurfacePackage(it)
                    ready = true
                }
            }
            P.FOCUS -> if (current) requestFocus()
            P.FOREGROUND -> if (current && ready && canLaunch()) {
                val request = data.getParcelable<PendingIntent>(P.REQUEST)
                if (request != null && request.creatorPackage == service.packageName &&
                    (Build.VERSION.SDK_INT < 31 || request.isActivity)) {
                    try {
                        val options = ActivityOptions.makeBasic()
                        if (Build.VERSION.SDK_INT >= 34)
                            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        activity.startIntentSender(request.intentSender, null, 0, 0, 0, options.toBundle())
                    } catch (_: Exception) { unavailable() }
                }
            }
        }
        true
    })

    @Suppress("DEPRECATION")
    private fun send(code: Int) {
        val remote = peer ?: return
        try {
            remote.send(Message.obtain(null, code).apply {
                replyTo = replies
                data = Bundle().apply {
                    putLong(P.SESSION, session)
                    putInt(P.WIDTH, width)
                    putInt(P.HEIGHT, height)
                    if (code == P.CONNECT) {
                        putBinder(P.TOKEN, hostToken)
                        putInt(P.DISPLAY, display.displayId)
                        if (Build.VERSION.SDK_INT >= 35) putParcelable(P.INPUT, rootSurfaceControl?.inputTransferToken)
                    }
                }
            })
        } catch (_: RemoteException) { if (code != P.CLOSE) unavailable() }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (!bound || name != service) return
            peer = Messenger(binder)
            session++
            send(P.CONNECT)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            peer = null
            ready = false
            postDelayed(timeout, 5000)
        }
        override fun onBindingDied(name: ComponentName) {
            disconnect()
            if (holder.surface.isValid) connect()
        }
        override fun onNullBinding(name: ComponentName) = unavailable()
    }

    private fun connect() {
        if (bound || width == 0 || height == 0) return
        bound = try { activity.bindService(Intent().setComponent(service), connection, Context.BIND_AUTO_CREATE) }
                catch (_: SecurityException) { false }
        if (bound) postDelayed(timeout, 5000) else unavailable()
    }

    private fun disconnect() {
        removeCallbacks(timeout)
        if (!bound) return
        send(P.CLOSE)
        peer = null
        bound = false
        ready = false
        activity.unbindService(connection)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = connect()
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (bound) send(P.RESIZE) else connect()
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) = disconnect()
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        activity.registerActivityLifecycleCallbacks(lifecycle)
    }

    override fun onDetachedFromWindow() {
        activity.unregisterActivityLifecycleCallbacks(lifecycle)
        disconnect()
        super.onDetachedFromWindow()
    }
}
