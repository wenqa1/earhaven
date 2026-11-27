/// 博主名 / 标签名归一化。
/// 目的：让 `Yuki`、`yuki `、`Ｙｕｋｉ` 被认成同一个人，避免几千条内容里出现一堆重复博主。
String normalizeName(String input) {
  final StringBuffer buffer = StringBuffer();

  for (final int rune in input.runes) {
    int code = rune;
    if (code == 0x3000) {
      code = 0x20;
    } else if (code >= 0xFF01 && code <= 0xFF5E) {
      code -= 0xFEE0;
    }
    buffer.writeCharCode(code);
  }

  return buffer
      .toString()
      .trim()
      .toLowerCase()
      .replaceAll(RegExp(r'\s+'), ' ')
      .trim();
}

/// 标签去掉开头的 `#`，其余按名字规则归一化。
String normalizeTag(String input) {
  final String withoutHash = input.trim().replaceFirst(RegExp(r'^#+'), '');
  return normalizeName(withoutHash);
}
