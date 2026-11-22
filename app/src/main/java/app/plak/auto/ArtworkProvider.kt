package app.plak.auto

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.plak.artwork.ImageDownload
import app.plak.artwork.OfflineArtwork
import app.plak.diagnostics.AppLog
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Serves browse artwork to Android Auto from `content://` URIs made by [ArtworkUris]: the image
 * is downloaded once into the app's cache and served from there; the kept artwork of downloaded
 * songs ([OfflineArtwork]) is served directly, without a network. Read-only; exported because
 * the car app reads it from its own process. Runs on binder threads, never the main thread.
 *
 * Deliberately independent of [app.plak.PlakApp]'s container: a provider can receive calls
 * before `Application.onCreate` has finished.
 */
class ArtworkProvider : ContentProvider() {
    private val cache by lazy {
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
        ArtworkCache(File(requireNotNull(context).cacheDir, "car-artwork")) { url -> ImageDownload.fetch(client, url) }
    }

    /** The kept artwork of downloaded songs, looked at first so the car shows it without a network. */
    private val keptDir by lazy { File(requireNotNull(context).filesDir, OfflineArtwork.DIR) }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Artwork is read-only")
        val url = ArtworkUris.sourceUrl(uri.pathSegments) ?: throw FileNotFoundException("Not an artwork URI")
        OfflineArtwork.storedFile(keptDir, url)?.let { kept ->
            try {
                return ParcelFileDescriptor.open(kept, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: FileNotFoundException) {
                // Deleted just now (its song is no longer kept); fall back to the cache.
            }
        }
        val file = try {
            cache.get(url)
        } catch (e: IOException) {
            AppLog.w(TAG, "artwork download failed: ${e.javaClass.simpleName}: ${e.message}")
            throw FileNotFoundException("Artwork unavailable")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = if (ArtworkUris.sourceUrl(uri.pathSegments) != null) "image/jpeg" else null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        const val TAG = "artwork"
    }
}

/**
 * A small file cache of downloaded images, keyed by URL. Bounded to [maxBytes]: after each
 * download the least recently used files are deleted. Safe to use from several threads; the
 * same URL is downloaded only once at a time.
 */
class ArtworkCache(
    private val dir: File,
    private val maxBytes: Long = MAX_CACHE_BYTES,
    private val fetch: (String) -> ByteArray,
) {
    private val locks = ConcurrentHashMap<String, Any>()

    /** The cached file for [url], downloading it first if needed. */
    fun get(url: String): File {
        val name = key(url)
        val file = File(dir, name)
        if (file.length() > 0) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val lock = locks.getOrPut(name) { Any() }
        synchronized(lock) {
            try {
                if (file.length() > 0) return file
                val bytes = fetch(url)
                dir.mkdirs()
                val temp = File.createTempFile(name, ".tmp", dir)
                temp.writeBytes(bytes)
                if (!temp.renameTo(file)) {
                    temp.delete()
                    throw IOException("could not store artwork")
                }
            } finally {
                locks.remove(name)
            }
        }
        trim(keep = file)
        return file
    }

    private fun trim(keep: File) {
        val all = dir.listFiles() ?: return
        // Leftovers of downloads interrupted by a process death.
        val staleBefore = System.currentTimeMillis() - 10 * 60_000L
        all.filter { it.name.endsWith(".tmp") && it.lastModified() < staleBefore }.forEach { it.delete() }
        val files = all.filter { it.isFile && !it.name.endsWith(".tmp") }
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes) break
            if (f == keep) continue
            val size = f.length()
            if (f.delete()) total -= size
        }
    }

    companion object {
        const val MAX_CACHE_BYTES = 20L * 1024 * 1024

        fun key(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
