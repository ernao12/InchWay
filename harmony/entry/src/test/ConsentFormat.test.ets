import { describe, it, expect } from '@ohos/hypium';
import {
  ConsentView,
  ERROR_CONSENT_HELP,
  ERROR_CONSENT_PROFILE,
  findConsentByScope,
  formatConsentSpeech,
  formatConsentStatusText,
  formatConsentTime,
  formatDataItemsSummary,
  formatRevokeConfirmText,
  isConsentRequiredCode,
  upsertConsentInList
} from '../main/ets/privacy/ConsentFormat';

function sampleHelp(granted: boolean, grantedAt: string | null, revokedAt: string | null): ConsentView {
  const v: ConsentView = {
    scope: 'HELP',
    title: '求助与位置共享',
    purpose: '用于发起求助、匹配附近志愿者与共享实时位置。',
    dataItems: [
      '发起求助时的位置（求助结束后只保留约 200 米精度）',
      '求助类型和备注（备注加密存储）'
    ],
    revokeEffect: '撤回后不能发起求助，也不能上线接单；你以前发起的求助会抹去备注，只留约 200 米精度的位置。',
    granted: granted,
    policyVersion: granted || revokedAt !== null ? 'v1' : null,
    grantedAt: grantedAt,
    revokedAt: revokedAt
  };
  return v;
}

function sampleProfile(): ConsentView {
  const v: ConsentView = {
    scope: 'PROFILE',
    title: '残障状况与出行画像',
    purpose: '用于按轮椅、视障、老年画像规划无障碍路线',
    dataItems: ['按轮椅、视障、老年画像规划路线时处理的出行画像', '辅助对象账号的身份'],
    revokeEffect: '撤回后只能用婴儿车、拉杆箱画像规划路线',
    granted: false,
    policyVersion: null,
    grantedAt: null,
    revokedAt: null
  };
  return v;
}

export default function consentFormatTest() {
  describe('ConsentFormat', () => {
    it('formatsConsentForScreenReaderSpeech', 0, () => {
      const view: ConsentView = sampleHelp(false, null, null);
      const speech: string = formatConsentSpeech(view);
      expect(speech.includes('单独同意：求助与位置共享。')).assertTrue();
      expect(speech.includes('用途：用于发起求助、匹配附近志愿者与共享实时位置。')).assertTrue();
      expect(speech.includes('发起求助时的位置（求助结束后只保留约 200 米精度）；求助类型和备注（备注加密存储）')).assertTrue();
      expect(speech.includes('可在设置页的隐私与授权中撤回')).assertTrue();
      expect(speech.includes('撤回后不能发起求助')).assertTrue();
      expect(speech.includes('。。')).assertFalse();

      const profileSpeech: string = formatConsentSpeech(sampleProfile());
      expect(profileSpeech.includes('用途：用于按轮椅、视障、老年画像规划无障碍路线。')).assertTrue();
      expect(profileSpeech.includes('撤回后只能用婴儿车、拉杆箱画像规划路线。')).assertTrue();
    });

    it('formatsConsentTimeAndStatus', 0, () => {
      expect(formatConsentTime('2026-12-14T08:30:00Z')).assertEqual('12-14 16:30');
      expect(formatConsentTime(null)).assertEqual('');
      expect(formatConsentTime('not-a-time')).assertEqual('');

      expect(formatConsentStatusText(sampleHelp(false, null, null))).assertEqual('未同意');
      expect(formatConsentStatusText(sampleHelp(true, '2026-12-14T08:30:00Z', null)))
        .assertEqual('已同意（12-14 16:30）');
      expect(formatConsentStatusText(sampleHelp(false, '2026-12-14T08:30:00Z', '2026-12-14T09:05:00Z')))
        .assertEqual('已撤回（12-14 17:05）');
    });

    it('helpersMatchScopeCodeAndListUpdate', 0, () => {
      const h: ConsentView = sampleHelp(false, null, null);
      const p: ConsentView = sampleProfile();
      const list: ConsentView[] = [h, p];

      expect(formatDataItemsSummary([])).assertEqual('无');
      expect(findConsentByScope(list, 'PROFILE')?.title).assertEqual('残障状况与出行画像');
      expect(formatRevokeConfirmText(p)).assertEqual('撤回“残障状况与出行画像”的后果：撤回后只能用婴儿车、拉杆箱画像规划路线。');

      expect(isConsentRequiredCode(ERROR_CONSENT_HELP, 'HELP')).assertTrue();
      expect(isConsentRequiredCode(ERROR_CONSENT_PROFILE, 'HELP')).assertFalse();
      expect(isConsentRequiredCode(ERROR_CONSENT_PROFILE, 'PROFILE')).assertTrue();
      expect(isConsentRequiredCode('A0400', 'PROFILE')).assertFalse();

      const updated: ConsentView = sampleHelp(true, '2026-12-14T10:00:00Z', null);
      const next: ConsentView[] = upsertConsentInList(list, updated);
      expect(next.length).assertEqual(2);
      expect(next[0].granted).assertTrue();
      expect(list[0].granted).assertFalse();
    });
  });
}
