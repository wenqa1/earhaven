class LibraryAudio {
  const LibraryAudio({
    required this.id,
    required this.title,
    required this.locator,
    required this.sizeBytes,
  });

  final String id;
  final String title;
  final String locator;
  final int sizeBytes;
}

abstract interface class AudioLibrary {
  Stream<List<LibraryAudio>> watchAudio();

  Future<bool> registerAudio({
    required String digest,
    required String title,
    required int sizeBytes,
  });
}
