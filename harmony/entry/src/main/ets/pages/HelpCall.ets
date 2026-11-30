// 呼叫志愿者（规划 §7.5 无障碍规范第 5 条）：防误触倒计时“3 秒后发出求助，再按一次取消”。
// 求助接口（W5 后端求助模块）还没上线：倒计时结束后如实说明没有发出，不假装成功。
import { PATTERN_CONFIRM } from '../alert/Phrases';
import { Haptics } from '../feedback/Haptics';
import { Speaker } from '../feedback/Speaker';

const COUNTDOWN_S: number = 3;

@Entry
@Component
struct HelpCall {
  @State remaining: number = 0;
  @State stateText: string = '按下大按钮后 3 秒发出求助，期间再按一次可以取消';

  private timer: number = -1;
  private speaker: Speaker = new Speaker();
  private haptics: Haptics = new Haptics();

  aboutToAppear(): void {
    this.speaker.init();
  }

  aboutToDisappear(): void {
    this.cancel(false);
    this.speaker.shutdown();
  }

  private start(): void {
    this.remaining = COUNTDOWN_S;
    this.stateText = `${this.remaining} 秒后发出求助，再按一次取消`;
    this.speaker.speak(this.stateText);
    this.haptics.play(PATTERN_CONFIRM);
    this.timer = setInterval(() => {
      this.remaining--;
      if (this.remaining > 0) {
        this.stateText = `${this.remaining} 秒后发出求助，再按一次取消`;
        return;
      }
      clearInterval(this.timer);
      this.timer = -1;
      this.stateText = '求助接口还在开发中（W5 后端求助模块），这次没有发出';
      this.speaker.speak(this.stateText);
    }, 1000);
  }

  private cancel(announce: boolean): void {
    if (this.timer >= 0) {
      clearInterval(this.timer);
      this.timer = -1;
      this.remaining = 0;
      this.stateText = '已取消';
      if (announce) {
        this.speaker.speak('已取消');
      }
    }
  }

  build() {
    Column({ space: 24 }) {
      Row() {
        Button('返回')
          .height(48)
          .fontSize(18)
          .backgroundColor('#F2F3F5')
          .fontColor('#0B0B0B')
          .accessibilityText('返回首页')
          .onClick(() => {
            this.getUIContext().getRouter().back();
          })
        Text('呼叫志愿者')
          .fontSize(22)
          .fontWeight(FontWeight.Bold)
          .margin({ left: 12 })
      }
      .width('90%')

      Button(this.remaining > 0 ? `取消（${this.remaining}）` : '呼叫志愿者')
        .width('90%')
        .height(160)
        .fontSize(36)
        .fontWeight(FontWeight.Bold)
        .backgroundColor(this.remaining > 0 ? '#D03B3B' : '#1C5CAB')
        .accessibilityText(this.remaining > 0 ? `取消求助，还剩 ${this.remaining} 秒` : '呼叫志愿者')
        .accessibilityDescription('双击后 3 秒内向附近志愿者发出求助，再次双击可以取消')
        .onClick(() => {
          if (this.remaining > 0) {
            this.cancel(true);
          } else {
            this.start();
          }
        })

      Text(this.stateText)
        .fontSize(22)
        .width('90%')
    }
    .width('100%')
    .height('100%')
    .padding({ top: 16 })
  }
}
