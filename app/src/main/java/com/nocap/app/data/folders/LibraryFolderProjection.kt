package com.nocap.app.data.folders

/** Same projection as Web: cut missing parent edges and the smallest UUID in each cycle. */
object LibraryFolderProjection {
    /** A public catalog row alone does not place a book in the personal shelf. */
    fun isShelfMember(isPrivate: Boolean, downloaded: Boolean, favorite: Boolean, hasProgress: Boolean, explicitLocation: Boolean): Boolean =
        isPrivate || downloaded || favorite || hasProgress || explicitLocation

    fun normalize(folders: Map<String, LibraryFolderRepository.Folder>): Map<String, LibraryFolderRepository.Folder> {
        val result = folders.mapValues { (_, folder) ->
            if (folder.parentId != null && !folders.containsKey(folder.parentId)) folder.copy(parentId = null) else folder
        }.toMutableMap()
        val complete = mutableSetOf<String>()
        for (id in result.keys) {
            if (id in complete) continue
            val path = mutableListOf<String>()
            val positions = mutableMapOf<String, Int>()
            var cursor: String? = id
            while (cursor != null && cursor !in complete) {
                val at = positions[cursor]
                if (at != null) {
                    val root = path.subList(at, path.size).minOrNull()!!
                    result[root] = result.getValue(root).copy(parentId = null)
                    break
                }
                positions[cursor] = path.size
                path.add(cursor)
                cursor = result[cursor]?.parentId
            }
            complete.addAll(path)
        }
        return result
    }

    fun path(folders: Map<String, LibraryFolderRepository.Folder>, id: String?): List<LibraryFolderRepository.Folder> {
        val path = mutableListOf<LibraryFolderRepository.Folder>()
        val seen = mutableSetOf<String>()
        var cursor = id
        while (cursor != null && seen.add(cursor)) {
            val folder = folders[cursor] ?: break
            path.add(folder)
            cursor = folder.parentId
        }
        return path.asReversed()
    }
}
