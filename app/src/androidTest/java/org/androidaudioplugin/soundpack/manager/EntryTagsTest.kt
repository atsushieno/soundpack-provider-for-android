package org.androidaudioplugin.soundpack.manager

import android.app.Activity
import android.provider.DocumentsContract
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.SoundpackFolderPickerActivity
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.regex.Pattern

/** Uses the English system picker and a unique fixture. Leave existing types and links alone. */
class EntryTagsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    private fun find(text: String) = requireNotNull(device.wait(Until.findObject(By.text(text)), 10_000)) {
        "Missing control: $text"
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureTags") == "true") {
            device.waitForIdle()
            device.takeScreenshot(File(context.cacheDir, "$name.png"))
        }
    }

    @Test fun editFilterAndRestore() {
        val registry = FolderRegistry.get(context)
        val name = "01-Drums-${UUID.randomUUID().toString().take(6)}"
        val folder = "/sdcard/Music/$name"
        val initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music/$name")
        val type = registry.types.save(null, "Drum test", "", listOf("*.wav"), setOf("sample"),
            emptySet(), SoundpackKind.ReadScope.ENTRIES_ONLY)
        var created = false
        try {
            check(device.executeShellCommand("mkdir $folder").isBlank())
            created = true
            device.executeShellCommand("touch $folder/Kick.wav $folder/Break.wav")
            val intent = registry.pickFolderIntent(setOf(type), false, initial)
            ActivityScenario.launchActivityForResult<SoundpackFolderPickerActivity>(intent).use { picker ->
                find(name)
                device.wait(Until.findObject(By.text(Pattern.compile("(?i)use this folder"))), 10_000)!!.click()
                device.wait(Until.findObject(By.text(Pattern.compile("(?i)allow"))), 10_000)!!.click()
                assertEquals(Activity.RESULT_OK, picker.result.resultCode)
                val id = picker.result.resultData!!.getStringExtra(FolderRegistry.EXTRA_FOLDER_ID)!!
                ActivityScenario.launch(MainActivity::class.java).use {
                    find("Browse").click()
                    // Isolate the fixture even when other publishers fill the tag strip.
                    val types = find("All types").parent.parent
                    // The newly added type is at the end of the horizontally scrolling row.
                    types.fling(Direction.RIGHT)
                    find(type.label).click()
                    fun selectTag(tag: String) {
                        // The same text can also appear in an entry's supporting text.
                        val selector = By.hasChild(By.text(tag)).clickable(true)
                        device.waitForIdle()
                        requireNotNull(device.wait(Until.findObject(selector), 5_000)).click()
                        device.waitForIdle()
                        assertTrue("Expected selected tag $tag", find(tag).parent.isChecked)
                    }
                    find("▼ $name (folder)")
                    fun edit(file: String, usage: String?) {
                        find("• $file").click()
                        find("Edit tags").click()
                        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)!!
                        if (usage == null) find("Use folder tags").click() else field.text = usage
                        assertTrue(device.wait(Until.hasObject(
                            By.clazz("android.widget.EditText").text(usage ?: "sample")), 5_000))
                        if (file == "Break" && usage != null) capture("manager-edit-tags")
                        find("Save").click()
                        assertTrue(device.wait(Until.gone(By.text("Save")), 5_000))
                        assertEquals((usage ?: "sample").split(' ').toSet(), registry.entryTags(id, "$file.wav").usage)
                    }
                    edit("Kick", "sample one-shot")
                    selectTag("sample")
                    edit("Break", "sample loop")
                    selectTag("loop")
                    find("• Break")
                    assertTrue(device.wait(Until.gone(By.text("• Kick")), 5_000))
                    capture("manager-tag-filter")
                    selectTag("All tags")
                    find("• Kick")
                    edit("Break", null)
                    // Refresh only after the last tap. The scan status row moves the file list.
                    registry.rescan(id)
                    assertEquals(setOf("sample", "one-shot"), registry.entryTags(id, "Kick.wav").usage)
                    assertEquals(setOf("sample"), registry.entryTags(id, "Break.wav").usage)
                }
            }
        } finally {
            registry.removeType(type.id)
            if (created) {
                device.executeShellCommand("rm -f $folder/Kick.wav $folder/Break.wav")
                device.executeShellCommand("rmdir $folder")
            }
        }
    }
}
