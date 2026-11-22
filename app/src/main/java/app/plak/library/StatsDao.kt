package app.plak.library

import androidx.room.Dao
import androidx.room.Query

/**
 * Read-only queries for the statistics screen. Kept apart from [LibraryDao] and aggregating in SQL:
 * 50,000 plays collapse into one row per distinct song before anything reaches memory.
 */
@Dao
internal interface StatsDao {
    /**
     * One row per song played at or after [since] (epoch millis), with its play count in that
     * span and its latest play. Pass 0 for the whole kept history.
     */
    @Query(
        """SELECT s.videoId AS videoId, s.title AS title, s.artists AS artists, s.album AS album,
                  s.durationText AS durationText, s.thumbnailUrl AS thumbnailUrl,
                  s.artistId AS artistId, s.albumId AS albumId,
                  h.plays AS plays, h.lastPlayedAt AS lastPlayedAt
           FROM (SELECT videoId, COUNT(*) AS plays, MAX(playedAt) AS lastPlayedAt
                 FROM history WHERE playedAt >= :since GROUP BY videoId) h
           JOIN songs s ON s.videoId = h.videoId""",
    )
    suspend fun songPlays(since: Long): List<SongPlays>
}

/** Query result of [StatsDao.songPlays]: a cached song and how often it was played in a period. */
internal data class SongPlays(
    val videoId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationText: String?,
    val thumbnailUrl: String?,
    val artistId: String?,
    val albumId: String?,
    val plays: Int,
    val lastPlayedAt: Long,
)
