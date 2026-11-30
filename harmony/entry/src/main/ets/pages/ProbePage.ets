// W0 模拟器能力验证页面：打开即自动检测，定位和通知由按钮触发（需要用户授权）。
// 每个结果卡片都合并成一个读屏焦点，读屏时一次念出“名称、状态、说明”。
import { common } from '@kit.AbilityKit';
import { appContext } from '../common/AppContext';
import {
  logResult,
  probeLocationFix,
  probeNotificationPublish,
  ProbeResult,
  runAutoProbes,
  STATUS_FAIL,
  STATUS_MANUAL,
  STATUS_OK
} from '../probe/CapabilityProbe';

@Entry
@Component
struct ProbePage {
  @State results: ProbeResult[] = [];
  @State running: boolean = false;
  @StorageProp('cardAction') cardAction: string = '';

  aboutToAppear(): void {
    this.runAll();
  }

  private abilityContext(): common.UIAbilityContext {
    return appContext();
  }

  private upsert(r: ProbeResult): void {
    const next: ProbeResult[] = this.results.slice();
    const idx: number = next.findIndex((x: ProbeResult) => x.id === r.id);
    if (idx >= 0) {
      next[idx] = r;
    } else {
      next.push(r);
    }
    this.results = next;
  }

  private async runAll(): Promise<void> {
    if (this.running) {
      return;
    }
    this.running = true;
    this.results = [];
    await runAutoProbes(this.abilityContext(), (r: ProbeResult) => {
      this.upsert(r);
    });
    this.running = false;
  }

  private async runLocation(): Promise<void> {
    const r: ProbeResult = await probeLocationFix(this.abilityContext());
    logResult(r);
    this.upsert(r);
  }

  private async runNotification(): Promise<void> {
    const r: ProbeResult = await probeNotificationPublish(this.abilityContext());
    logResult(r);
    this.upsert(r);
  }

  private statusColor(status: string): ResourceColor {
    if (status === STATUS_OK) {
      return '#006300';
    }
    if (status === STATUS_FAIL) {
      return '#D03B3B';
    }
    if (status === STATUS_MANUAL) {
      return '#52514E';
    }
    return '#898781';
  }

  build() {
    Column({ space: 12 }) {
      Text('寸步无碍 · 模拟器能力检测')
        .fontSize(24)
        .fontWeight(FontWeight.Bold)
        .width('100%')

      if (this.cardAction.length > 0) {
        Text(`已从桌面卡片拉起：${this.cardAction}`)
          .fontSize(16)
          .fontColor('#0A59F7')
          .width('100%')
      }

      Row({ space: 8 }) {
        Button(this.running ? '检测中…' : '重新检测')
          .layoutWeight(1)
          .height(48)
          .fontSize(15)
          .enabled(!this.running)
          .accessibilityText(this.running ? '正在检测' : '重新检测全部能力')
          .onClick(() => {
            this.runAll();
          })
        Button('获取定位')
          .layoutWeight(1)
          .height(48)
          .fontSize(15)
          .accessibilityText('获取一次定位')
          .onClick(() => {
            this.runLocation();
          })
        Button('测试通知')
          .layoutWeight(1)
          .height(48)
          .fontSize(15)
          .accessibilityText('发送一条测试通知')
          .onClick(() => {
            this.runNotification();
          })
      }
      .width('100%')

      List({ space: 8 }) {
        ForEach(this.results, (r: ProbeResult) => {
          ListItem() {
            Column({ space: 4 }) {
              Row() {
                Text(r.name)
                  .fontSize(17)
                  .fontWeight(FontWeight.Medium)
                  .layoutWeight(1)
                Text(r.status)
                  .fontSize(15)
                  .fontWeight(FontWeight.Medium)
                  .fontColor(this.statusColor(r.status))
              }
              .width('100%')

              Text(r.detail)
                .fontSize(13)
                .fontColor('#52514E')
                .width('100%')
            }
            .padding(12)
            .borderRadius(12)
            .backgroundColor('#F2F3F5')
            .width('100%')
            .accessibilityGroup(true)
            .accessibilityText(`${r.name}，${r.status}。${r.detail}`)
          }
        }, (r: ProbeResult) => `${r.id}-${r.status}-${r.detail.length}`)
      }
      .layoutWeight(1)
      .width('100%')
    }
    .padding(16)
    .width('100%')
    .height('100%')
  }
}
