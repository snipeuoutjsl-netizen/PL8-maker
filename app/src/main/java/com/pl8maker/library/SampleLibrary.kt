package com.pl8maker.library

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A place the sample browser can show. */
sealed class BrowserLocation {
    abstract val title: String

    /** A folder inside the app's own storage. */
    data class Local(val dir: File, override val title: String) : BrowserLocation()

    /** A folder on the phone the user granted access to (Storage Access Framework). */
    data class Tree(val treeUri: Uri, val documentId: String, override val title: String) : BrowserLocation()
}

data class BrowserEntry(
    val name: String,
    val isFolder: Boolean,
    /** For files: a URI the decoder can read. */
    val uri: Uri?,
    /** For folders: where tapping it goes. */
    val location: BrowserLocation?,
)

/** A top-level source in the browser's sidebar. */
data class BrowserRoot(val location: BrowserLocation, val removable: Boolean)

class SampleLibrary(private val context: Context) {
    private val samplesDir = File(context.filesDir, "samples")
    val starterDir = File(samplesDir, "Starter Kit")
    val importedDir = File(samplesDir, "My Samples")
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    suspend fun prepare() = withContext(Dispatchers.IO) {
        importedDir.mkdirs()
        StarterKit.ensure(starterDir)
    }

    fun roots(): List<BrowserRoot> {
        val list = mutableListOf(
            BrowserRoot(BrowserLocation.Local(starterDir, "Starter Kit"), removable = false),
            BrowserRoot(BrowserLocation.Local(importedDir, "My Samples"), removable = false),
        )
        for (uriString in folderUris()) {
            val uri = Uri.parse(uriString)
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: continue
            list += BrowserRoot(BrowserLocation.Tree(uri, docId, folderTitle(docId)), removable = true)
        }
        return list
    }

    /** Remembers a folder picked with the system folder picker. */
    fun addFolder(treeUri: Uri) {
        context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putStringSet(KEY_FOLDERS, folderUris() + treeUri.toString()).apply()
    }

    fun removeFolder(treeUri: Uri) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        prefs.edit().putStringSet(KEY_FOLDERS, folderUris() - treeUri.toString()).apply()
    }

    private fun folderUris(): Set<String> = prefs.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()

    suspend fun list(location: BrowserLocation): List<BrowserEntry> = withContext(Dispatchers.IO) {
        val entries = when (location) {
            is BrowserLocation.Local -> listLocal(location.dir)
            is BrowserLocation.Tree -> listTree(location)
        }
        entries.sortedWith(compareBy<BrowserEntry>({ !it.isFolder }, { it.name.lowercase() }))
    }

    private fun listLocal(dir: File): List<BrowserEntry> =
        (dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }.mapNotNull { f ->
            when {
                f.isDirectory -> BrowserEntry(f.name, true, null, BrowserLocation.Local(f, f.name))
                isAudio(f.name) -> BrowserEntry(f.name, false, Uri.fromFile(f), null)
                else -> null
            }
        }

    private fun listTree(loc: BrowserLocation.Tree): List<BrowserEntry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(loc.treeUri, loc.documentId)
        val out = mutableListOf<BrowserEntry>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        context.contentResolver.query(children, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1) ?: continue
                val mime = c.getString(2) ?: ""
                if (name.startsWith(".")) continue
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    out += BrowserEntry(name, true, null, BrowserLocation.Tree(loc.treeUri, id, name))
                } else if (mime.startsWith("audio/") || isAudio(name)) {
                    out += BrowserEntry(name, false, DocumentsContract.buildDocumentUriUsingTree(loc.treeUri, id), null)
                }
            }
        }
        return out
    }

    /** Copies files picked with the system file picker into "My Samples". */
    suspend fun import(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        importedDir.mkdirs()
        var count = 0
        for (uri in uris) {
            val name = displayName(uri) ?: "sample-${System.currentTimeMillis()}.wav"
            var target = File(importedDir, name)
            var n = 2
            while (target.exists()) target = File(importedDir, name.substringBeforeLast('.') + " ($n)." + name.substringAfterLast('.', "wav")).also { n++ }
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
                count++
            }
        }
        count
    }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun folderTitle(docId: String): String =
        docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Phone storage" }

    companion object {
        private const val KEY_FOLDERS = "folders"
        private val audioExtensions = setOf("wav", "mp3", "flac", "ogg", "oga", "opus", "aif", "aiff", "m4a", "aac", "mp4")

        fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in audioExtensions

        fun displayNameOf(uri: Uri): String =
            Uri.decode(uri.lastPathSegment ?: "Sample").substringAfterLast('/').substringAfterLast(':')
    }
}
