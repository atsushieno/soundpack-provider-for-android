package org.androidaudioplugin.soundpack.sample.nativeclient

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.SurfaceView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.regex.Pattern

/** Requires an unlocked device and the reference Manager. Never grants access or edits a folder. */
class PanelUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Test fun visiblePanelAndPicker() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        assumeTrue(InstrumentationRegistry.getArguments().getString("panelUi") == "true")
        val device = UiDevice.getInstance(instrumentation)
        fun button(label: String) = requireNotNull(device.wait(Until.findObject(
            By.text(Pattern.compile(label, Pattern.CASE_INSENSITIVE))), 8000)) { "Missing control: $label" }
        fun waitForOrientation(landscape: Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 8000
            while ((device.displayWidth > device.displayHeight) != landscape) {
                check(SystemClock.elapsedRealtime() < deadline) { "Orientation did not change" }
                SystemClock.sleep(100)
            }
            device.waitForIdle()
        }

        ActivityScenario.launch(PanelActivity::class.java).use { scenario ->
            button("Soundpack Manager").click()
            button("Add folder")
            scenario.recreate()
            button("Add folder")
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            assertTrue(device.wait(Until.hasObject(By.clazz(SurfaceView::class.java)), 8000))
            waitForOrientation(landscape = true)
            button("Add folder")
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            waitForOrientation(landscape = false)
            button("Add folder").click()
            button("Choose folder and link").click()
            button("Use this folder")
            // Back may go up a directory. Stop sending it as soon as the system picker leaves.
            val picker = device.currentPackageName
            for (step in 1..12) {
                if (device.currentPackageName != picker) break
                device.pressBack()
                device.waitForIdle()
            }
            button("Add folder")
        }
    }

    /** Optional round trip after linking a dedicated folder containing the sample Sines.sf2. */
    @Test fun readLinkedSoundFont() {
        val id = InstrumentationRegistry.getArguments().getString("panelPackId")
        assumeTrue(id != null)
        val browser = SoundpackBrowser(context)
        val source = browser.sources().single {
            it.legacy == null && it.endpoint.packageName == "org.androidaudioplugin.soundpack.manager"
        }
        val collection = browser.packs(source).single { it.pack.id == id }
        val item = browser.entries(collection, EntryQuery(path = "Sines.sf2")).single()
        val expected = instrumentation.context.assets.open("Sines.sf2").use { it.readBytes() }
        browser.open(item.identity).use { session ->
            session.openEntry().createInputStream().use { assertArrayEquals(expected, it.readBytes()) }
        }
        assertFalse(context.contentResolver.persistedUriPermissions.any {
            DocumentsContract.isTreeUri(it.uri) &&
                org.androidaudioplugin.soundpack.host.FolderRegistry.packIdFor(it.uri) == id
        })
    }
}
