// 敏感个人信息单独同意框与撤回确认框（SEC-05）：
// 面向视障用户，打开时读屏先读标题，每段文字和两个按钮都有清楚的 accessibilityText；
// “同意”和“不同意”两个按钮都不默认选中，单列排布保证读屏和触控清晰。
import { accessibility } from '@kit.AccessibilityKit';
import { Palette } from '../components/Palette';
import { ConsentView, formatRevokeConfirmText } from './ConsentFormat';

const BUNDLE: string = 'com.inchway.assist';

function announceTitle(title: string): void {
  try {
    if (accessibility.isOpenTouchGuideSync()) {
      const info: accessibility.EventInfo = new accessibility.EventInfo('announceForAccessibility', BUNDLE, 'common');
      info.textAnnouncedForAccessibility = title;
      accessibility.sendAccessibilityEvent(info);
    }
  } catch (e) {
    // 读屏未开启或不支持无障碍事件时忽略
  }
}

function emptyConsent(): ConsentView {
  const empty: ConsentView = {
    scope: 'HELP',
    title: '',
    purpose: '',
    dataItems: [],
    revokeEffect: '',
    granted: false,
    policyVersion: null,
    grantedAt: null,
    revokedAt: null
  };
  return empty;
}

@CustomDialog
export struct ConsentDialog {
  controller: CustomDialogController;
  item: ConsentView = emptyConsent();
  onAgree: () => void = () => {};
  onDisagree: () => void = () => {};

  aboutToAppear(): void {
    // 打开时让读屏先读出弹窗标题
    announceTitle(`单独同意：${this.item.title}`);
  }

  build() {
    Column({ space: 12 }) {
      // 标题放在最前且可聚焦，保证读屏进入弹框先读标题
      Text(this.item.title)
        .fontSize(22)
        .fontWeight(FontWeight.Bold)
        .fontColor(Palette.TEXT)
        .width('100%')
        .accessibilityLevel('yes')
        .accessibilityText(`单独同意：${this.item.title}`)

      Scroll() {
        Column({ space: 10 }) {
          Text('用途')
            .fontSize(16)
            .fontWeight(FontWeight.Bold)
            .fontColor(Palette.TEXT)
            .width('100%')
            .accessibilityLevel('yes')
            .accessibilityText('用途说明')
          Text(this.item.purpose)
            .fontSize(17)
            .fontColor(Palette.TEXT)
            .width('100%')
            .accessibilityLevel('yes')
            .accessibilityText(`用途：${this.item.purpose}`)

          Text('涉及的敏感个人信息')
            .fontSize(16)
            .fontWeight(FontWeight.Bold)
            .fontColor(Palette.TEXT)
            .width('100%')
            .accessibilityLevel('yes')
            .accessibilityText('涉及的敏感个人信息')
          ForEach(this.item.dataItems, (line: string, idx: number) => {
            Text(`· ${line}`)
              .fontSize(16)
              .fontColor(Palette.TEXT)
              .width('100%')
              .accessibilityLevel('yes')
              .accessibilityText(`涉及的信息第 ${idx + 1} 项：${line}`)
          }, (line: string, idx: number) => `${idx}-${line}`)

          Text('撤回方式与后果')
            .fontSize(16)
            .fontWeight(FontWeight.Bold)
            .fontColor(Palette.TEXT)
            .width('100%')
            .accessibilityLevel('yes')
            .accessibilityText('撤回方式与后果')
          Text(`你随时可以在设置页的“隐私与授权”中撤回。${this.item.revokeEffect}`)
            .fontSize(16)
            .fontColor(Palette.TEXT_SECONDARY)
            .width('100%')
            .accessibilityLevel('yes')
            .accessibilityText(`撤回方式：可在设置页的隐私与授权中撤回。${this.item.revokeEffect}`)
        }
        .width('100%')
      }
      .constraintSize({ maxHeight: 320 })
      .width('100%')

      // 两个按钮都不默认选中、采用同等中性外观，由用户明确点击选择
      Button('同意')
        .width('100%')
        .height(60)
        .fontSize(22)
        .backgroundColor(Palette.BUTTON_SECONDARY)
        .fontColor(Palette.TEXT)
        .border({ width: 2, color: Palette.TEXT, radius: 12 })
        .accessibilityText(`同意${this.item.title}`)
        .onClick(() => {
          this.controller.close();
          this.onAgree();
        })

      Button('不同意')
        .width('100%')
        .height(60)
        .fontSize(22)
        .backgroundColor(Palette.BUTTON_SECONDARY)
        .fontColor(Palette.TEXT)
        .border({ width: 2, color: Palette.TEXT, radius: 12 })
        .accessibilityText(`不同意${this.item.title}`)
        .onClick(() => {
          this.controller.close();
          this.onDisagree();
        })
    }
    .width('100%')
    .padding(20)
    .backgroundColor(Palette.PAGE)
    .borderRadius(20)
  }
}

@CustomDialog
export struct RevokeConsentDialog {
  controller: CustomDialogController;
  item: ConsentView = emptyConsent();
  onConfirm: () => void = () => {};
  onCancel: () => void = () => {};

  aboutToAppear(): void {
    announceTitle(`确认撤回：${this.item.title}`);
  }

  build() {
    Column({ space: 14 }) {
      Text(`撤回“${this.item.title}”？`)
        .fontSize(22)
        .fontWeight(FontWeight.Bold)
        .fontColor(Palette.TEXT)
        .width('100%')
        .accessibilityLevel('yes')
        .accessibilityText(`确认撤回${this.item.title}`)

      Text(formatRevokeConfirmText(this.item))
        .fontSize(17)
        .fontColor(Palette.TEXT)
        .width('100%')
        .accessibilityLevel('yes')
        .accessibilityText(formatRevokeConfirmText(this.item))

      Button('确认撤回')
        .width('100%')
        .height(60)
        .fontSize(22)
        .backgroundColor(Palette.BUTTON_SECONDARY)
        .fontColor(Palette.ERROR)
        .border({ width: 2, color: Palette.ERROR, radius: 12 })
        .accessibilityText(`确认撤回${this.item.title}`)
        .onClick(() => {
          this.controller.close();
          this.onConfirm();
        })

      Button('取消')
        .width('100%')
        .height(60)
        .fontSize(22)
        .backgroundColor(Palette.BUTTON_SECONDARY)
        .fontColor(Palette.TEXT)
        .border({ width: 2, color: Palette.TEXT, radius: 12 })
        .accessibilityText('取消撤回')
        .onClick(() => {
          this.controller.close();
          this.onCancel();
        })
    }
    .width('100%')
    .padding(20)
    .backgroundColor(Palette.PAGE)
    .borderRadius(20)
  }
}
