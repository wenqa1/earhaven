import 'package:flutter/services.dart';

class MediaProbeResult {
  const MediaProbeResult({
    required this.title,
    this.artist = '',
    this.album = '',
    this.durationMs = 0,
    this.sampleRate = 0,
    this.channels = 0,
    this.bitrate = 0,
  });

  final String title;
  final String artist;
  final String album;
  final int durationMs;
  final int sampleRate;
  final int channels;
  final int bitrate;
}

/// 元数据与内嵌封面读取。
/// Android 用 MediaMetadataRetriever，iOS 用 AVAsset；两边各写一个实现。
abstract interface class MediaProbe {
  Future<MediaProbeResult?> probe(String uri);

  Future<Uint8List?> readEmbeddedCover(String uri);
}

/// Android 实现待接入（M2）。当前只是把通道搭好，未实现时安静地返回 null。
class MethodChannelMediaProbe implements MediaProbe {
  const MethodChannelMediaProbe();

  static const MethodChannel _channel = MethodChannel(
    'com.pcxx.nightwhisper/media_probe',
  );

  @override
  Future<MediaProbeResult?> probe(String uri) async {
    try {
      final Map<String, Object?>? raw = await _channel
          .invokeMapMethod<String, Object?>('probe', <String, Object?>{
            'uri': uri,
          });
      if (raw == null) {
        return null;
      }
      return MediaProbeResult(
        title: raw['title'] as String? ?? '',
        artist: raw['artist'] as String? ?? '',
        album: raw['album'] as String? ?? '',
        durationMs: (raw['durationMs'] as num?)?.toInt() ?? 0,
        sampleRate: (raw['sampleRate'] as num?)?.toInt() ?? 0,
        channels: (raw['channels'] as num?)?.toInt() ?? 0,
        bitrate: (raw['bitrate'] as num?)?.toInt() ?? 0,
      );
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  @override
  Future<Uint8List?> readEmbeddedCover(String uri) async {
    try {
      return await _channel.invokeMethod<Uint8List>('readEmbeddedCover', <
        String,
        Object?
      >{'uri': uri});
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }
}
