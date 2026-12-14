package com.sonora.musica

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/* Base de datos local: descargas, playlists y marcadores. */

@Entity(tableName = "downloads", indices = [Index(value = ["videoId", "video"], unique = true)])
data class Download(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val videoId: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    /** Dirección "content://" en MediaStore (las descargas antiguas tenían una ruta de archivo). */
    val path: String,
    val thumb: String?,
    val video: Boolean,
    val added: Long
)

/** Referencia a una canción que sigue sirviendo aunque cambie de sitio (teléfono, descarga u online). */
data class SongRef(
    val songId: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val remoteId: String?,
    val artUrl: String?
)

fun Song.ref() = SongRef(id, title, artist, duration, remoteId, artUrl)

/** Busca la canción guardada en la biblioteca; si era de YouTube y no está descargada, suena online. */
fun SongRef.resolve(library: List<Song>): Song? =
    library.firstOrNull { it.id == songId && it.title == title }
        ?: remoteId?.let { r -> library.firstOrNull { it.remoteId == r } ?: OnlineTrack(r, title, artist, durationMs, artUrl).song() }
        ?: library.firstOrNull { it.title == title && it.artist == artist }

@Entity(tableName = "playlists")
data class Playlist(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String,
    val created: Long
)

@Entity(tableName = "playlist_items", indices = [Index("playlistId")])
data class PlaylistItem(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "itemId") val itemId: Long = 0,
    val playlistId: Long,
    @Embedded val song: SongRef
)

@Entity(tableName = "bookmarks")
data class Bookmark(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "markId") val markId: Long = 0,
    @Embedded val song: SongRef,
    val positionMs: Long,
    val created: Long
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY added DESC")
    fun all(): Flow<List<Download>>

    @Query("SELECT * FROM downloads")
    suspend fun list(): List<Download>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(d: Download)

    @Query("UPDATE downloads SET path = :path WHERE rowId = :rowId")
    suspend fun setPath(rowId: Long, path: String)

    @Query("DELETE FROM downloads WHERE rowId = :rowId")
    suspend fun delete(rowId: Long)

    @Query("SELECT * FROM downloads WHERE rowId = :rowId")
    suspend fun byId(rowId: Long): Download?
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE")
    fun playlists(): Flow<List<Playlist>>

    @Query("SELECT * FROM playlist_items ORDER BY itemId")
    fun items(): Flow<List<PlaylistItem>>

    @Insert suspend fun insert(p: Playlist): Long
    @Insert suspend fun insert(i: PlaylistItem)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query("DELETE FROM playlist_items WHERE playlistId = :id")
    suspend fun deleteItems(id: Long)

    @Query("DELETE FROM playlist_items WHERE itemId = :itemId")
    suspend fun deleteItem(itemId: Long)

    @Query("SELECT * FROM bookmarks ORDER BY created DESC")
    fun bookmarks(): Flow<List<Bookmark>>

    @Insert suspend fun insert(b: Bookmark)

    @Query("DELETE FROM bookmarks WHERE markId = :markId")
    suspend fun deleteBookmark(markId: Long)
}

@Database(entities = [Download::class, Playlist::class, PlaylistItem::class, Bookmark::class], version = 2, exportSchema = false)
abstract class SonoraDb : RoomDatabase() {
    abstract fun downloads(): DownloadDao
    abstract fun library(): LibraryDao

    companion object {
        private const val SONG = "`songId` INTEGER NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `remoteId` TEXT, `artUrl` TEXT"

        /** La versión 1 solo tenía descargas: se conservan y se añaden las tablas nuevas. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `created` INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `playlist_items` (`itemId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `playlistId` INTEGER NOT NULL, $SONG)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_items_playlistId` ON `playlist_items` (`playlistId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `bookmarks` (`markId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, $SONG, `positionMs` INTEGER NOT NULL, `created` INTEGER NOT NULL)")
            }
        }

        @Volatile private var instance: SonoraDb? = null
        fun get(ctx: Context): SonoraDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(ctx.applicationContext, SonoraDb::class.java, "sonora.db")
                .addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
