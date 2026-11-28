class AudioImportFile {
  const AudioImportFile({required this.name, required this.openRead});

  final String name;
  final Stream<List<int>> Function() openRead;
}

class ImportCancellation {
  bool get isCancelled => _cancelled;
  bool _cancelled = false;

  void cancel() => _cancelled = true;
}

class AudioImportResult {
  const AudioImportResult({
    this.added = 0,
    this.duplicates = 0,
    this.failedNames = const [],
    this.cancelled = false,
  });

  final int added;
  final int duplicates;
  final List<String> failedNames;
  final bool cancelled;
}
