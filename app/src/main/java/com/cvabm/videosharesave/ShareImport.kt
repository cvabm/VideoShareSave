package com.cvabm.videosharesave

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class CachedVideo(
    val originalUri: Uri,
    val cacheFile: File,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    var galleryUri: Uri? = null
)

object ShareImport {
    fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> uriFromStream(intent)?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> uris.addAll(uriListFromStream(intent))
            Intent.ACTION_VIEW -> intent.data?.let { uris.add(it) }
        }
        if (uris.isEmpty()) {
            intent.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i).uri?.let { uris.add(it) }
                }
            }
        }
        return uris.distinct()
    }

    fun isShareIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == Intent.ACTION_SEND ||
            action == Intent.ACTION_SEND_MULTIPLE ||
            action == Intent.ACTION_VIEW
    }

    fun cacheDir(context: Context): File {
        return File(context.cacheDir, "shared_videos").apply { mkdirs() }
    }

    fun clearCache(context: Context) {
        cacheDir(context).listFiles()?.forEach { it.delete() }
    }

    fun cacheVideo(context: Context, source: Uri): CachedVideo {
        val resolver = context.contentResolver
        tryTakePersistable(resolver, source)

        val mime = resolver.getType(source)?.takeIf { it.isNotBlank() } ?: guessMime(source)
        val rawName = queryDisplayName(resolver, source) ?: defaultName(mime)
        val displayName = sanitizeFileName(ensureExtension(rawName, mime))
        val reportedSize = querySize(resolver, source)

        val dest = uniqueFile(cacheDir(context), displayName)
        val copied = copyUriToFile(resolver, source, dest)
        if (copied <= 0L) {
            dest.delete()
            throw IOException("读取分享影片失败，可能尚未从云端下载到本机")
        }
        return CachedVideo(
            originalUri = source,
            cacheFile = dest,
            displayName = dest.name,
            mimeType = mime,
            sizeBytes = copied.coerceAtLeast(reportedSize)
        )
    }

    private fun uriFromStream(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    private fun uriListFromStream(intent: Intent): List<Uri> {
        val list = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        }
        return list.orEmpty()
    }

    private fun tryTakePersistable(resolver: ContentResolver, uri: Uri) {
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // 谷歌相册通常只给临时读权限，收到后立刻拷到缓存即可
        } catch (_: Exception) {
        }
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else null
            }
        }.getOrNull()?.takeIf { !it.isNullOrBlank() }
    }

    private fun querySize(resolver: ContentResolver, uri: Uri): Long {
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0) cursor.getLong(index) else 0L
                } else 0L
            }
        }.getOrNull() ?: 0L
    }

    private fun copyUriToFile(resolver: ContentResolver, source: Uri, dest: File): Long {
        resolver.openInputStream(source)?.use { input ->
            FileOutputStream(dest).use { output ->
                return input.copyTo(output)
            }
        }
        val pfd = resolver.openFileDescriptor(source, "r")
            ?: throw IOException("无法打开分享的影片")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            FileOutputStream(dest).use { output ->
                return input.copyTo(output)
            }
        }
    }

    private fun guessMime(uri: Uri): String {
        val ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase(Locale.US)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
    }

    private fun defaultName(mime: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        return "share_$stamp${extensionFor(mime)}"
    }

    private fun extensionFor(mime: String): String {
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        return if (ext.isNullOrBlank()) ".mp4" else ".${ext}"
    }

    private fun ensureExtension(name: String, mime: String): String {
        if (name.contains('.')) return name
        return name + extensionFor(mime)
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return cleaned.ifBlank { "video_${UUID.randomUUID().toString().take(8)}.mp4" }
    }

    private fun uniqueFile(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while (true) {
            val file = File(dir, "${stem}_$i$ext")
            if (!file.exists()) return file
            i++
        }
    }
}
