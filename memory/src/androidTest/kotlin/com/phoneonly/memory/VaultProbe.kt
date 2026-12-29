package com.phoneonly.memory

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.security.KeyStore
import java.util.UUID

/** Self-instrument only the disposable library test package, never the installed app. */
class VaultProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val test = runCatching {
            val ctx = targetContext
            check(ctx.packageName == "com.phoneonly.memory.test")
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val vault = Vault(ctx)
            check(vault.latest() == null && !keyStore.containsAlias("phoneonly.task.v1"))
            val marker = UUID.randomUUID().toString()
            val dest = ctx.cacheDir.resolve("probe.enc")
            check(!dest.exists())
            vault.save(marker)
            check(keyStore.containsAlias("phoneonly.task.v1") && Vault(ctx).latest() == marker)
            val file = ctx.noBackupFilesDir.resolve("last-task.enc")
            check(runCatching { vault.export(false) { dest.outputStream() } }
                .exceptionOrNull() is IllegalArgumentException && !dest.exists())
            vault.export(true) { dest.outputStream() }
            val encrypted = dest.readBytes()
            check(encrypted.contentEquals(file.readBytes()))
            check(ctx.dataDir.walkTopDown().filter { it.isFile }.none {
                it.readBytes().toString(Charsets.ISO_8859_1).contains(marker)
            })
            vault.save(marker)
            check(!encrypted.contentEquals(file.readBytes()) && vault.latest() == marker)
            // Leave the fixture and key in place for uninstall / reinstall verification.
            result.putString("vault", "clean-start,keystore,roundtrip,deny,export,scan,fresh-iv")
        }
        test.exceptionOrNull()?.let { result.putString("failure",it.javaClass.simpleName) }
        finish(if (test.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,result)
    }
}
