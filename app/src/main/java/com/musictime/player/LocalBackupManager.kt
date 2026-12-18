package com.musictime.player

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader

object LocalBackupManager {
    fun writeBackup(context: Context, uri: Uri, json: String): Boolean {
        return runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            true
        }.getOrDefault(false)
    }

    fun readBackup(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }
        }.getOrNull()
    }
}
