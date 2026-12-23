package st.monochrome.app.data

import kotlinx.coroutines.flow.StateFlow
import st.monochrome.core.Playlists as CorePlaylists

class Playlists internal constructor(private val core: CorePlaylists, val state: StateFlow<PlaylistsState>) {
    fun create(name: String, tracks: List<Track> = emptyList(), description: String = "", cover: String? = null, isPublic: Boolean = false): UserPlaylist =
        core.create(name, tracks, description, cover, isPublic)

    fun createMany(playlists: List<ImportedPlaylist>, description: String, isPublic: Boolean): List<UserPlaylist> =
        core.createMany(playlists, description, isPublic)

    fun update(id: String, name: String, description: String, cover: String?, isPublic: Boolean) =
        core.updatePlaylist(id, name, description, cover, isPublic)

    fun setPublic(id: String, isPublic: Boolean) = core.setPublic(id, isPublic)

    fun delete(id: String) = core.delete(id)

    fun createFolder(name: String, cover: String? = null): UserFolder = core.createFolder(name, cover)

    fun createAlbumFolder(name: String, cover: String? = null): UserFolder = core.createAlbumFolder(name, cover)

    fun setFolderAlbums(folderId: String, albumIds: List<String>) = core.setFolderAlbums(folderId, albumIds)

    fun updateFolder(id: String, name: String, cover: String?) = core.updateFolder(id, name, cover)

    fun deleteFolder(id: String) = core.deleteFolder(id)

    fun moveToFolder(playlistId: String, folderId: String?) = core.moveToFolder(playlistId, folderId)

    fun addToFolder(folderId: String, playlistIds: List<String>) = core.addToFolder(folderId, playlistIds)

    fun addTracks(id: String, tracks: List<Track>): Int = core.addTracks(id, tracks)

    fun removeAt(id: String, index: Int) = core.removeAt(id, index)

    fun setOrder(id: String, tracks: List<SavedTrack>) = core.setOrder(id, tracks)

    fun togglePin(id: String) = core.togglePin(id)

    fun clear() = core.clear()
}
