import 'dart:io';

/// 开发者命令行工具。
///
/// 用法：
///   dart run tool/dev.dart `<command>`
///
/// 所有命令都在项目根目录执行，跨 Windows / macOS / Linux。
Future<void> main(List<String> args) async {
  final String command = args.isEmpty ? 'help' : args.first;
  final List<String> rest = args.skip(1).toList();

  switch (command) {
    case 'setup':
      await _run('flutter', <String>['pub', 'get']);
      await _run('flutter', <String>['doctor']);
    case 'run':
      await _run('flutter', <String>['run', ...rest]);
    case 'preview':
      // 不接手机也能看界面：跑在 Chrome 里，适合调布局。
      await _run('flutter', <String>['run', '-d', 'chrome', ...rest]);
    case 'check':
      await _check();
    case 'fmt':
      await _run('dart', <String>['format', 'lib', 'test', 'tool']);
    case 'build':
      await _build(rest);
    case 'clean':
      await _run('flutter', <String>['clean']);
    case 'doctor':
      await _run('flutter', <String>['doctor', '-v']);
    case 'version':
      stdout.writeln('Earhaven ${_version()}');
    case 'help':
    case '--help':
    case '-h':
      _help();
    default:
      stderr.writeln('未知命令：$command\n');
      _help();
      exitCode = 64;
  }
}

Future<void> _check() async {
  await _run('dart', <String>[
    'format',
    '--output=none',
    '--set-exit-if-changed',
    'lib',
    'test',
    'tool',
  ]);
  await _run('flutter', <String>['analyze']);
  await _run('flutter', <String>['test']);
  stdout.writeln('\n全部检查通过。');
}

Future<void> _build(List<String> args) async {
  final bool split = args.contains('--split');
  final List<String> buildArgs = <String>['build', 'apk', '--release'];
  if (split) {
    buildArgs.add('--split-per-abi');
  }

  await _run('flutter', buildArgs);

  final Directory output = Directory('build/app/outputs/flutter-apk');
  final List<File> apks = output.existsSync()
      ? output
            .listSync()
            .whereType<File>()
            .where(
              (File file) =>
                  file.path.endsWith('.apk') &&
                  file.uri.pathSegments.last.contains('release'),
            )
            .toList()
      : <File>[];

  if (apks.isEmpty) {
    stderr.writeln('构建完成但没有找到 APK。');
    exit(1);
  }

  final String version = _version();
  final Directory dist = Directory('dist');
  dist.createSync(recursive: true);

  for (final File apk in apks) {
    final String rawName = apk.uri.pathSegments.last;
    final String suffix = rawName
        .replaceFirst('app-', '')
        .replaceFirst('.apk', '');
    final File target = File('dist/Earhaven-$version-$suffix.apk');
    apk.copySync(target.path);
    final double sizeMb = target.lengthSync() / 1024 / 1024;
    stdout.writeln('已输出 ${target.path}（${sizeMb.toStringAsFixed(1)} MB）');
  }
}

Future<void> _run(String executable, List<String> args) async {
  stdout.writeln('> $executable ${args.join(' ')}');
  final Process process = await Process.start(
    executable,
    args,
    mode: ProcessStartMode.inheritStdio,
    runInShell: Platform.isWindows,
  );
  final int code = await process.exitCode;
  if (code != 0) {
    stderr.writeln('\n命令失败（退出码 $code）：$executable ${args.join(' ')}');
    exit(code);
  }
}

String _version() {
  final String pubspec = File('pubspec.yaml').readAsStringSync();
  final RegExpMatch? match = RegExp(
    r'^version:\s*([^\s]+)',
    multiLine: true,
  ).firstMatch(pubspec);
  return match?.group(1)?.split('+').first ?? '0.0.0';
}

void _help() {
  stdout.writeln('''
Earhaven 开发工具

  dart run tool/dev.dart setup      拉依赖并检查环境
  dart run tool/dev.dart run        跑到已连接的 Android 设备
  dart run tool/dev.dart preview    跑在 Chrome，快速看界面
  dart run tool/dev.dart check      格式检查 + 静态分析 + 测试
  dart run tool/dev.dart fmt        格式化 lib / test / tool
  dart run tool/dev.dart build      打 release APK，输出到 dist/
  dart run tool/dev.dart build --split   按 ABI 拆分，体积更小
  dart run tool/dev.dart clean      清理构建产物
  dart run tool/dev.dart doctor     查看完整环境报告
  dart run tool/dev.dart version    打印当前版本号
''');
}
