package com.mobiletracer.app.storage

import android.content.Context
import android.net.Uri
import java.io.File

data class SavedLabInfo(
    val labName: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

/**
 * Offline-first local `.mtr` lab file storage backed by app-private storage (`files/labs/`),
 * plus Storage Access Framework [Uri] import/export helpers.
 */
class LabFileStorage(private val context: Context) {

    private val labsDir: File
        get() = File(context.filesDir, "labs").apply { if (!exists()) mkdirs() }

    fun saveLab(labName: String, mtrBytes: ByteArray): SavedLabInfo {
        val sanitized = sanitizeFileName(labName)
        val fileName = if (sanitized.endsWith(".mtr", ignoreCase = true)) sanitized else "$sanitized.mtr"
        val file = File(labsDir, fileName)
        file.writeBytes(mtrBytes)
        return SavedLabInfo(
            labName = fileName.removeSuffix(".mtr"),
            fileName = fileName,
            sizeBytes = file.length(),
            lastModifiedMs = file.lastModified()
        )
    }

    fun loadLab(fileName: String): ByteArray {
        val file = File(labsDir, fileName)
        require(file.exists()) { "Saved lab '$fileName' does not exist" }
        return file.readBytes()
    }

    fun deleteLab(fileName: String): Boolean {
        val file = File(labsDir, fileName)
        return file.exists() && file.delete()
    }

    fun listSavedLabs(): List<SavedLabInfo> =
        labsDir.listFiles { f -> f.isFile && f.name.endsWith(".mtr", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                SavedLabInfo(
                    labName = file.name.removeSuffix(".mtr"),
                    fileName = file.name,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified()
                )
            }
            .orEmpty()

    fun exportToUri(uri: Uri, mtrBytes: ByteArray): Boolean = runCatching {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(mtrBytes)
            out.flush()
        } != null
    }.getOrDefault(false)

    fun importFromUri(uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.getOrNull()

    private fun sanitizeFileName(raw: String): String {
        val trimmed = raw.trim().ifEmpty { "untitled-lab" }
        return trimmed.replace(Regex("[^A-Za-z0-9._ -]"), "_")
    }
}
