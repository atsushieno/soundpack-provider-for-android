package org.androidaudioplugin.soundpack.host.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderLabelsTest {
    private val storage = "com.android.externalstorage.documents"

    @Test fun locationsReadLikeTheFileManager() {
        assertEquals("Internal storage › Download › SF2", folderLocation(storage, "primary:Download/SF2"))
        assertEquals("Internal storage", folderLocation(storage, "primary:"))
        assertEquals("Storage 1A2B-3C4D › Strings", folderLocation(storage, "1A2B-3C4D:Strings"))
        assertEquals("Documents › SFZ", folderLocation(storage, "home:SFZ"))
        assertNull(folderLocation("com.example.cloud", "opaque:42"))
        assertNull(folderLocation(storage, "opaque"))
    }

    @Test fun summariesNameWhatIsMissing() {
        assertEquals("3 SF2", contentSummary(listOf("SFZ" to 0, "SF2" to 3)))
        assertEquals("No SFZ or SF2 files found here", contentSummary(listOf("SFZ" to 0, "SF2" to 0)))
    }
}
