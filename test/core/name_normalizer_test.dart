import 'package:flutter_test/flutter_test.dart';
import 'package:nightwhisper/core/utils/name_normalizer.dart';

void main() {
  group('normalizeName', () {
    test('去掉首尾空格并转小写', () {
      expect(normalizeName('  Yuki ASMR  '), 'yuki asmr');
    });

    test('全角字母和全角空格转半角', () {
      expect(normalizeName('Ｙｕｋｉ　ＡＳＭＲ'), 'yuki asmr');
    });

    test('连续空白压成一个空格', () {
      expect(normalizeName('雨夜    耳语'), '雨夜 耳语');
    });

    test('中文不转拼音，只做形状归一', () {
      expect(normalizeName('小雨ASMR'), '小雨asmr');
    });
  });

  group('normalizeTag', () {
    test('去掉一个井号', () {
      expect(normalizeTag('#舔耳'), '舔耳');
    });

    test('去掉多个井号与空格', () {
      expect(normalizeTag('  ## 触发音 '), '触发音');
    });

    test('英文标签统一小写', () {
      expect(normalizeTag('#ASMR'), 'asmr');
    });
  });
}
