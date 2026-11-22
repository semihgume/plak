@file:OptIn(UnstableApi::class)

package app.plak.artwork

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

/**
 * The media session's artwork loader (notification, lock screen, the car's now-playing screen):
 * Media3's own loader, except that an artwork URI of a kept image is read from the phone, so a
 * downloaded song shows its cover without a network. If that file cannot be read, the URI is
 * loaded as before.
 */
class OfflineBitmapLoader(
    private val artwork: OfflineArtwork,
    private val delegate: BitmapLoader,
) : BitmapLoader {

    /** Media3's default loader for [context], as a session builds it when none is given. */
    constructor(context: Context, artwork: OfflineArtwork) : this(
        artwork,
        DataSourceBitmapLoader.Builder(context)
            .setMaximumOutputDimension(MediaSession.getBitmapDimensionLimit(context) * 2 - 1)
            .build(),
    )

    override fun supportsMimeType(mimeType: String): Boolean = delegate.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = delegate.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val file = artwork.fileFor(uri.toString()) ?: return delegate.loadBitmap(uri)
        return Futures.catchingAsync(
            delegate.loadBitmap(Uri.fromFile(file)),
            Exception::class.java,
            { delegate.loadBitmap(uri) },
            MoreExecutors.directExecutor(),
        )
    }
}
