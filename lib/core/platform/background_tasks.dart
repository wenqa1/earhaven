import 'package:flutter/services.dart';

/// 长任务与后台执行。
/// Android 走前台服务；iOS 只允许前台执行，退到后台会被系统挂起。
abstract interface class BackgroundTasks {
  bool get supportsBackgroundWork;

  Future<void> startConversionTask({
    required String id,
    required String title,
  });

  Future<void> stopTask(String id);
}

class MethodChannelBackgroundTasks implements BackgroundTasks {
  const MethodChannelBackgroundTasks();

  static const MethodChannel _channel = MethodChannel(
    'com.pcxx.nightwhisper/background_tasks',
  );

  @override
  bool get supportsBackgroundWork => true;

  @override
  Future<void> startConversionTask({
    required String id,
    required String title,
  }) async {
    try {
      await _channel.invokeMethod<void>('startConversionTask', <String, Object?>{
        'id': id,
        'title': title,
      });
    } on MissingPluginException {
      // M3 接入前台服务后再实现；现在静默跳过。
    } on PlatformException {
      // 通知权限被拒時不应中断转码，交由上层提示。
    }
  }

  @override
  Future<void> stopTask(String id) async {
    try {
      await _channel.invokeMethod<void>('stopTask', <String, Object?>{
        'id': id,
      });
    } on MissingPluginException {
      // 同上。
    } on PlatformException {
      // 同上。
    }
  }
}
