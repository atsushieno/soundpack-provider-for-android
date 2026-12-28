package org.androidaudioplugin.soundpack

import org.junit.Assert.*
import org.junit.Test

class SoundpackV2Test {
    @Test fun formatAndUsageAreIndependent() {
        for (kind in SoundpackKind.BUILT_IN + SoundpackKind.forId("my.audio")) {
            assertTrue(ResourceType.from(kind).usage.isEmpty())
        }
        val sf2 = ResourceType.from(SoundpackKind.SF2)
        assertTrue(EntryQuery(type = "sf2").matches("Kit.sf2", null, setOf("instrument", "drums"), sf2))
        assertTrue(EntryQuery(type = "sf2").matches("Unknown.sf2", null, emptySet(), sf2))
    }

    @Test fun anyFormatAndAllTags() {
        val type = ResourceType("drums", "Loops", patterns = listOf("*.wav"),
            mimeTypes = setOf("audio/flac"), usage = setOf("loop"))
        val q = EntryQuery(type.id, setOf("sample"), setOf(".wav"), setOf("audio/flac"))
        val both = setOf("sample", "loop")
        assertTrue(q.matches("Kick.WAV", null, both, type))
        assertTrue(q.matches("Kick.bin", "audio/flac", both, type))
        assertFalse(q.matches("Kick.wav", null, both))
        assertFalse(q.matches("Kick.wav", null, setOf("loop"), type))
        assertFalse(q.matches("Kick.wav", null, setOf("sample"), type))
        assertFalse(q.matches("Kick.ogg", null, both, type))
    }

    @Test fun namesAndPaths() {
        assertTrue(SoundpackV2.validNamespace("org.example", "org.example.keys"))
        assertFalse(SoundpackV2.validNamespace("org.example", "org.examples.keys"))
        for (path in listOf("", "/escape", ".file", "../escape", "keys/../a", "keys/.hidden/a"))
            assertTrue(runCatching { EntryQuery(path = path) }.isFailure)
        assertTrue(runCatching { EntryQuery(limit = 1001) }.isFailure)
        assertTrue(runCatching { EntryQuery(offset = -1) }.isFailure)
    }
}
