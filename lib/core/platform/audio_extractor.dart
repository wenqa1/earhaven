import 'package:flutter/services.dart';

import '../errors/app_exception.dart';

class ExtractionRequest {
  const ExtractionRequest({
    required this.sourceUri,
    required this.targetUri,
  });

  final String sourceUri;
  final String targetUri;
}

class ExtractionResult {
  const ExtractionResult({
    required this.outputUri,
    required this.durationMs,
    this.coverBytes,
  });

  final String outputUri;
  final int durationMs;
  final Uint8List? coverBytes;
}

/// 视频转音频。
/// Android：MediaExtractor + MediaMuxer 快速通道，ffmpeg 兜底。
/// iOS：AVAssetReader + AVAssetWriter，不使用 ffmpeg。
abstract interface class AudioExtractor {
  bool get supportsLosslessFastPath;

  Future<ExtractionResult> extract(ExtractionRequest request);
}

class MethodChannelAudioExtractor implements AudioExtractor {
  const MethodChannelAudioExtractor();

  static const MethodChannel _channel = MethodChannel(
    'com.pcxx.nightwhisper/audio_extractor',
  );

  @override
  bool get supportsLosslessFastPath => true;

  @override
  Future<ExtractionResult> extract(ExtractionRequest request) async {
    try {
      final Map<String, Object?>? raw = await _channel
          .invokeMapMethod<String, Object?>('extract', <String, Object?>{
            'sourceUri': request.sourceUri,
            'targetUri': request.targetUri,
          });
      if (raw == null || raw['outputUri'] is! String) {
        throw const UnknownFailure(code: 'extract_empty', detail: '转码没有返回结果');
      }
      return ExtractionResult(
        outputUri: raw['outputUri']! as String,
        durationMs: (raw['durationMs'] as num?)?.toInt() ?? 0,
        coverBytes: raw['coverBytes'] as Uint8List?,
      );
    } on MissingPluginException {
      throw const UnknownFailure(
        code: 'extract_unavailable',
        detail: '转码通道尚未接入',
      );
    } on PlatformException catch (error) {
      throw UnknownFailure(code: error.code, detail: error.message);
    }
  }
}
