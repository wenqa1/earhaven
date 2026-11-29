import '../../library/domain/audio_library.dart';

class HomeResumeAudio {
  const HomeResumeAudio({
    required this.audio,
    required this.position,
    this.duration,
  });

  final LibraryAudio audio;
  final Duration position;
  final Duration? duration;
}

class HomeLibrarySnapshot {
  const HomeLibrarySnapshot({this.recent = const [], this.resume});

  final List<LibraryAudio> recent;
  final HomeResumeAudio? resume;
}

abstract interface class HomeLibraryRepository {
  Stream<HomeLibrarySnapshot> watchHome();
}
