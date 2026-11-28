class LibraryAudio {
  const LibraryAudio({
    required this.id,
    required this.locationId,
    required this.title,
    required this.locator,
    required this.sizeBytes,
    this.isAvailable = true,
  });

  final String id;
  final String locationId;
  final String title;
  final String locator;
  final int sizeBytes;
  final bool isAvailable;
}

abstract interface class AudioLibrary {
  Stream<List<LibraryAudio>> watchAudio();

  Future<bool> registerAudio({
    required String digest,
    required String title,
    required int sizeBytes,
  });
}
