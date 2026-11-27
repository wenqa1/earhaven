import 'package:flutter/foundation.dart';

@immutable
class PlatformCapabilities {
  const PlatformCapabilities({
    required this.canScanWholeStorage,
    required this.canRunBackgroundJobs,
    required this.requiresLocalNetworkPermission,
    required this.supportsSystemShare,
  });

  final bool canScanWholeStorage;
  final bool canRunBackgroundJobs;
  final bool requiresLocalNetworkPermission;
  final bool supportsSystemShare;
}

/// 平台能力查询。业务层只问能力，不写 `Platform.isAndroid`。
abstract interface class PlatformInfo {
  PlatformCapabilities get capabilities;
}

class DefaultPlatformInfo implements PlatformInfo {
  const DefaultPlatformInfo();

  @override
  PlatformCapabilities get capabilities {
    final bool isAndroid = defaultTargetPlatform == TargetPlatform.android;
    final bool isIOS = defaultTargetPlatform == TargetPlatform.iOS;

    return PlatformCapabilities(
      canScanWholeStorage: isAndroid,
      canRunBackgroundJobs: isAndroid,
      requiresLocalNetworkPermission: isIOS,
      supportsSystemShare: true,
    );
  }
}
