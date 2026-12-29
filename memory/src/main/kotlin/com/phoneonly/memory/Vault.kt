package com.phoneonly.memory

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Only the last task summary is retained. No key, expression or screen is exported in plaintext.
class Vault internal constructor(context: Context, private val injected: SecretKey?) {
    constructor(context: Context) : this(context,null)
    private val file = File(context.noBackupFilesDir, "last-task.enc")
    private val alias = "phoneonly.task.v1"
    private fun key(): SecretKey {
        injected?.let { return it }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias,null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance("AES","AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return generator.generateKey()
    }

    fun save(summary: String) {
        require(summary.length <= 512)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        val data = cipher.iv + cipher.doFinal(summary.toByteArray())
        val temp = File.createTempFile("task-", ".tmp",file.parentFile)
        try {
            temp.outputStream().use { it.write(data); it.fd.sync() }
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    fun latest(): String? {
        if (!file.exists()) return null
        val data = file.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,data,0,12))
        return String(cipher.doFinal(data,12,data.size-12), Charsets.UTF_8)
    }
    fun export(confirmed: Boolean, destination: () -> java.io.OutputStream) {
        require(confirmed) { "需用户确认" }
        val bytes = file.readBytes()
        destination().use { it.write(bytes) }
    }
    fun erase() { Files.deleteIfExists(file.toPath()) }
}
