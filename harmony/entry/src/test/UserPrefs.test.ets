import { describe, it, expect } from '@ohos/hypium';
import {
  clampSpeechRate,
  normalizeContactName,
  normalizePhone,
  parseVibrationLevel,
  scalePattern,
  spellDigits,
  vibrationLabel
} from '../main/ets/common/UserPrefs';

export default function userPrefsTest() {
  describe('UserPrefs', () => {
    it('speechRateIsClamped', 0, () => {
      // FR-H06：语速 0.5–2.0，超出范围的存不进去（夹到边界），浮点误差按一位小数取整
      expect(clampSpeechRate(0.3)).assertEqual(0.5);
      expect(clampSpeechRate(2.5)).assertEqual(2);
      expect(clampSpeechRate(1.1 + 0.1)).assertEqual(1.2);
      expect(clampSpeechRate(Number.NaN)).assertEqual(1);
    });

    it('vibrationScalesPulsesOnly', 0, () => {
      // 弱 0.6 倍、强 1.5 倍，只改振动段，停顿不变；每段限制在 20–1000 毫秒
      expect(scalePattern([300], 'NORMAL')).assertDeepEquals([300]);
      expect(scalePattern([300], 'WEAK')).assertDeepEquals([180]);
      expect(scalePattern([600, 100, 600], 'STRONG')).assertDeepEquals([900, 100, 900]);
      expect(scalePattern([800], 'STRONG')).assertDeepEquals([1000]);
      expect(scalePattern([30], 'WEAK')).assertDeepEquals([20]);
      expect(parseVibrationLevel('LOUD')).assertEqual('NORMAL');
      expect(parseVibrationLevel('WEAK')).assertEqual('WEAK');
      expect(vibrationLabel('STRONG')).assertEqual('强');
    });

    it('emergencyContact', 0, () => {
      // FR-H12：号码去掉空格、短横线、括号后是 3–20 位数字（开头可以带 +），称呼 1–20 个字
      expect(normalizePhone('138 0000 0000')).assertEqual('13800000000');
      expect(normalizePhone('+86-138-0000-0000')).assertEqual('+8613800000000');
      expect(normalizePhone('(010) 1234-5678')).assertEqual('01012345678');
      expect(normalizePhone('120')).assertEqual('120');
      expect(normalizePhone('12')).assertEqual('');
      expect(normalizePhone('138abc')).assertEqual('');
      expect(normalizePhone('1+38')).assertEqual('');
      expect(normalizePhone('')).assertEqual('');
      expect(normalizeContactName('  妈妈 ')).assertEqual('妈妈');
      expect(normalizeContactName('   ')).assertEqual('');
      expect(normalizeContactName('一二三四五六七八九十一二三四五六七八九十一')).assertEqual('');
      expect(spellDigits('120')).assertEqual('1 2 0');
    });
  });
}
