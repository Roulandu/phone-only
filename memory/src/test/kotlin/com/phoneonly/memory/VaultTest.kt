package com.phoneonly.memory

import java.io.ByteArrayOutputStream
import javax.crypto.KeyGenerator
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class VaultTest {
    @Test fun encryptionAndExport() {
        val context = RuntimeEnvironment.getApplication()
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = Vault(context,key)
        val sample = "TEMP_MARKER_9827"
        store.save(sample)
        assertEquals(sample,store.latest())
        val file = context.noBackupFilesDir.resolve("last-task.enc")
        val blob = file.readBytes()
        assertFalse(String(blob).contains(sample))
        assertThrows(IllegalArgumentException::class.java) {
            store.export(false) { error("must not create destination") }
        }
        val bytes = ByteArrayOutputStream()
        store.export(true) { bytes }
        assertArrayEquals(blob,bytes.toByteArray())
        store.save(sample)
        assertFalse(blob.contentEquals(file.readBytes()))
        store.save("NEW_MARKER")
        assertEquals("NEW_MARKER",store.latest())
        store.erase()
        assertNull(store.latest())
    }
}
