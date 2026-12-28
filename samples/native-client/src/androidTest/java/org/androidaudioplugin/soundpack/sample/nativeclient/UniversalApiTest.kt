package org.androidaudioplugin.soundpack.sample.nativeclient

import android.content.*
import android.os.*
import android.view.SurfaceControlViewHost
import androidx.test.platform.app.InstrumentationRegistry
import org.androidaudioplugin.soundpack.client.*
import org.androidaudioplugin.soundpack.SoundpackV2.Panel as P
import org.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.*

class UniversalApiTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun queryAndOpen() {
        assertEquals(0, NativeClient.init(app))
        val request = JSONObject()
        fun query(op: String): JSONArray {
            val result = NativeClient.query(request.put("op", op).toString())
            return JSONArray(requireNotNull(result) { NativeClient.lastError() })
        }
        val sources = query("sources")
        val sf2 = (0 until sources.length()).map(sources::getJSONObject).single {
            it.getString("package") == "org.androidaudioplugin.soundpack.sample.sf2"
        }
        request.put("authority", sf2.getString("authority"))
        assertTrue(query("types").length() > 0)
        val pack = query("packs").getJSONObject(0)
        request.put("pack_id", pack.getString("pack_id"))
        assertTrue(query("metadata-providers").length() > 0)
        request.put("type", "sf2").put("usage", JSONArray().put("instrument").put("lead")).put("path", "Sines.sf2")
        val item = query("entries").getJSONObject(0)
        val result = NativeClient.describe(item.getString("identity"))
        assertNotNull(NativeClient.lastError(), result)
        assertEquals("Sines.sf2", result!![0])
        request.put("name", "filename")
        assertEquals("ready", query("metadata").getJSONObject(0).getString("details_state"))
    }

    /** Service protocol smoke test. Real input routing still needs a visible SurfaceView. */
    @Test @Suppress("DEPRECATION")
    fun remoteSessions() {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= 30)
        val target = SoundpackBrowser(app).sources().mapNotNull {
            runCatching { ManagementTarget.resolve(app, it) }.getOrNull()
        }.first { it.service != null }
        assertNotNull(target.activity)
        val connected = ArrayBlockingQueue<Messenger>(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { connected.offer(Messenger(service)) }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        assertTrue(app.bindService(Intent().setComponent(target.service), connection, Context.BIND_AUTO_CREATE))
        try {
            val service = requireNotNull(connected.poll(6, TimeUnit.SECONDS))
            val reply = ArrayBlockingQueue<Long>(4)
            fun client() = Messenger(Handler(Looper.getMainLooper()) { msg ->
                val pkg = msg.data.getParcelable<SurfaceControlViewHost.SurfacePackage>(P.SURFACE)
                if (pkg != null) {
                    pkg.release()
                    reply.offer(msg.data.getLong(P.SESSION))
                }
                true
            })
            val a = client()
            val b = client()
            val token = Binder()
            fun send(client: Messenger, id: Long, code: Int) {
                service.send(Message.obtain(null, code).apply {
                    replyTo = client
                    data = Bundle().apply {
                        putLong(P.SESSION, id)
                        putBinder(P.TOKEN, token)
                        putInt(P.DISPLAY, 0)
                        putInt(P.WIDTH, if (code == P.RESIZE) 600 else 720)
                        putInt(P.HEIGHT, 800)
                    }
                })
            }
            fun attach(client: Messenger, id: Long) {
                send(client, id, P.CONNECT)
                assertEquals(id, reply.poll(8, TimeUnit.SECONDS))
                send(client, id, P.RESIZE)
            }
            attach(a, 1)
            attach(b, 2)
            send(a, 1, P.CLOSE)
            attach(a, 3)
            send(a, 3, P.CLOSE)
            send(b, 2, P.CLOSE)
        } finally { app.unbindService(connection) }
    }
}
