package com.cvabm.videosharesave

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.IOException

object GallerySaver {
    const val ALBUM_DIR = "影片入库"

    fun saveVideo(context: Context, video: CachedVideo): Uri {
        if (!video.cacheFile.exists() || video.cacheFile.length() <= 0L) {
            throw IOException("缓存影片已失效，请重新从谷歌相册分享")
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, video)
        } else {
            saveViaFile(context, video)
        }
    }

    private fun saveViaMediaStore(context: Context, video: CachedVideo): Uri {
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, video.displayName)
            put(MediaStore.Video.Media.MIME_TYPE, video.mimeType)
            put(
                MediaStore.Video.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_DCIM}/$ALBUM_DIR"
            )
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val outUri = resolver.insert(collection, values)
            ?: throw IOException("无法在相册中创建影片条目")
        try {
            resolver.openOutputStream(outUri)?.use { output ->
                FileInputStream(video.cacheFile).use { input ->
                    val copied = input.copyTo(output)
                    if (copied <= 0L) throw IOException("写入相册失败")
                }
            } ?: throw IOException("无法写入相册")
            val done = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(outUri, done, null, null)
            return outUri
        } catch (e: Exception) {
            runCatching { resolver.delete(outUri, null, null) }
            throw e
        }
    }

    private fun saveViaFile(context: Context, video: CachedVideo): Uri {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            ALBUM_DIR
        )
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("无法创建相册目录")
        }
        val dest = uniqueDest(dir, video.displayName)
        FileInputStream(video.cacheFile).use { input ->
            dest.outputStream().use { output ->
                val copied = input.copyTo(output)
                if (copied <= 0L) throw IOException("写入相册失败")
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DATA, dest.absolutePath)
            put(MediaStore.Video.Media.DISPLAY_NAME, dest.name)
            put(MediaStore.Video.Media.MIME_TYPE, video.mimeType)
        }
        val inserted = context.contentResolver.insert(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            values
        )
        MediaScannerConnection.scanFile(
            context,
            arrayOf(dest.absolutePath),
            arrayOf(video.mimeType),
            null
        )
        return inserted ?: Uri.fromFile(dest)
    }

    private fun uniqueDest(dir: File, name: String): File {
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
