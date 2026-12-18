package org.netzpfuscher.xcb_can.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkerPresetStoreTest {
    @Test
    fun missingFileUsesDefaultPresets() {
        val directory = Files.createTempDirectory("xcb-marker-defaults").toFile()
        try {
            val store = MarkerPresetStore(File(directory, "xcb-marker-presets.json"))
            assertEquals(MarkerPresetStore.DEFAULT_PRESETS, store.load())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun savesAndLoadsEightLabels() {
        val directory = Files.createTempDirectory("xcb-marker-labels").toFile()
        val file = File(directory, "xcb-marker-presets.json")
        try {
            val store = MarkerPresetStore(file)
            val longLabel = "x".repeat(MarkerPresetStore.MAX_LABEL_LENGTH + 10)
            val labels = listOf("Start", "", "Charge start", longLabel, "Brake", "Fault", "Note", "End")
            val saved = store.save(labels)
            assertEquals("", saved[1])
            assertEquals(MarkerPresetStore.MAX_LABEL_LENGTH, saved[3].length)
            assertEquals(saved, store.load())
            assertEquals("Start", store.load()[0])
            assertEquals("End", store.load()[7])
        } finally {
            directory.deleteRecursively()
        }
    }
}
