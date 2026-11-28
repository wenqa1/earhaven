enum LibraryView { creators, folders, tags, playlists }

class LibraryGroup {
  const LibraryGroup({
    required this.id,
    required this.name,
    required this.trackCount,
  });

  final String id;
  final String name;
  final int trackCount;
}

abstract interface class LibraryRepository {
  Stream<List<LibraryGroup>> watchGroups(LibraryView view);

  Future<String> createPlaylist(String name);

  Future<void> renamePlaylist(String id, String name);

  Future<void> deletePlaylist(String id);
}
