import 'audio_library.dart';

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

class PlaylistDetail {
  const PlaylistDetail({required this.name, required this.members});

  final String name;
  final List<PlaylistMember> members;
}

class PlaylistMember {
  const PlaylistMember({required this.id, required this.title, this.audio});

  final String id;
  final String title;
  final LibraryAudio? audio;
}

abstract interface class LibraryRepository {
  Stream<List<LibraryGroup>> watchGroups(LibraryView view);

  Future<String> createPlaylist(String name);

  Future<void> renamePlaylist(String id, String name);

  Future<void> deletePlaylist(String id);

  Stream<PlaylistDetail?> watchPlaylist(String id);

  Future<void> addLocalTrack(String playlistId, String trackId);

  Future<void> removeTrack(String playlistId, String trackId);
}
