package app.plak.library

internal enum class SongWrite { ADDED, UPDATED, UNCHANGED }

/**
 * Inserts or updates one cached song. Must run inside a transaction.
 *
 * A null field in [incoming] keeps the stored value: a song seen through a view that lacks the
 * album or thumbnail should not erase what an earlier view provided; the same holds for the artist
 * and album ids, each on its own (a non-null incoming id replaces the stored one). With [onlyIfNewer] (backup
 * import) an incoming row older than the stored one is ignored, so importing an old backup never
 * overwrites fresher metadata and importing the same backup twice changes nothing.
 */
internal suspend fun LibraryDao.putSong(incoming: SongEntity, onlyIfNewer: Boolean): SongWrite {
    val existing = song(incoming.videoId)
    if (existing == null) {
        insertSong(incoming)
        return SongWrite.ADDED
    }
    if (onlyIfNewer && incoming.updatedAt < existing.updatedAt) return SongWrite.UNCHANGED
    val merged = incoming.copy(
        album = incoming.album ?: existing.album,
        durationText = incoming.durationText ?: existing.durationText,
        thumbnailUrl = incoming.thumbnailUrl ?: existing.thumbnailUrl,
        artistId = incoming.artistId ?: existing.artistId,
        albumId = incoming.albumId ?: existing.albumId,
        updatedAt = maxOf(incoming.updatedAt, existing.updatedAt),
    )
    if (merged == existing) return SongWrite.UNCHANGED
    updateSong(merged)
    return SongWrite.UPDATED
}
