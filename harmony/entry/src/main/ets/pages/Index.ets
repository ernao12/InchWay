// 首页（规划 §7.5 Home）：单列大按钮，朗读顺序等于视觉顺序。主操作按钮宽 90%、高 120 vp。
import { appContext, CARD_CALL_KEY } from '../common/AppContext';
import { AppSettings } from '../common/AppSettings';
import { LAST_SPOKEN_KEY, Speaker } from '../feedback/Speaker';

@Entry
@Component
struct Index {
  @State statusText: string = '正在读取设置…';
  @State loggedIn: boolean = false;
  /** 桌面卡片点“呼叫志愿者”时 EntryAbility 写入的时间戳：变化时打开求助页并直接开始倒计时。 */
  @StorageLink(CARD_CALL_KEY) @Watch('onCardCall') cardCallAt: number = 0;
  private handledCardCall: number = 0;
  private speaker: Speaker = new Speaker();

  aboutToAppear(): void {
    this.speaker.init();
  }

  aboutToDisappear(): void {
    this.speaker.shutdown();
  }

  private repeatLast(): void {
    const last: string | undefined = AppStorage.get<string>(LAST_SPOKEN_KEY);
    this.speaker.speak(last !== undefined && last.length > 0 ? last : '还没有播报过内容');
  }

  onPageShow(): void {
    this.refreshStatus();
    this.onCardCall();
  }

  onCardCall(): void {
    if (this.cardCallAt > this.handledCardCall) {
      this.handledCardCall = this.cardCallAt;
      try {
        this.getUIContext().getRouter().pushUrl({ url: 'pages/HelpCall', params: { autoStart: true } });
      } catch (e) {
        // 页面栈满或正在跳转时打不开，用户可以手动点“呼叫志愿者”
      }
    }
  }

  private async refreshStatus(): Promise<void> {
    const s: AppSettings = await AppSettings.load(appContext());
    this.loggedIn = s.token.length > 0;
    const who: string = this.loggedIn ? `已登录 ${s.username}` : '还没登录，请先到设置里登录';
    const profile: string = s.profile === 'VI' ? '视障' : '轮椅';
    const source: string = s.useReplay ? '轨迹回放' : '实时定位';
    this.statusText = `${who}；出行画像：${profile}；定位：${source}`;
  }

  build() {
    Column({ space: 20 }) {
      Text('寸步无碍')
        .fontSize(34)
        .fontWeight(FontWeight.Bold)
        .width('90%')
        .accessibilityLevel('yes')

      Text(this.statusText)
        .fontSize(18)
        .fontColor('#52514E')
        .width('90%')

      Button('开始出行')
        .width('90%')
        .height(120)
        .fontSize(32)
        .fontWeight(FontWeight.Bold)
        .accessibilityText('开始出行')
        .accessibilityDescription('打开出行模式，前方有障碍时用语音和振动提醒')
        .onClick(() => {
          this.getUIContext().getRouter().pushUrl({ url: 'pages/Travel' });
        })

      Button('盲道引导')
        .width('90%')
        .height(96)
        .fontSize(30)
        .fontWeight(FontWeight.Bold)
        .backgroundColor('#0B6E4F')
        .accessibilityText('盲道引导')
        .accessibilityDescription('用相机识别前方的黄色盲道，走偏时用语音和振动提醒')
        .onClick(() => {
          this.getUIContext().getRouter().pushUrl({ url: 'pages/TactileGuide' });
        })

      Button('呼叫志愿者')
        .width('90%')
        .height(120)
        .fontSize(32)
        .fontWeight(FontWeight.Bold)
        .backgroundColor('#1C5CAB')
        .accessibilityText('呼叫志愿者')
        .accessibilityDescription('双击后 3 秒内向附近志愿者发出求助，再次双击可以取消')
        .onClick(() => {
          this.getUIContext().getRouter().pushUrl({ url: 'pages/HelpCall' });
        })

      Button('重复播报')
        .width('90%')
        .height(120)
        .fontSize(32)
        .fontWeight(FontWeight.Bold)
        .backgroundColor('#52514E')
        .accessibilityText('重复播报')
        .accessibilityDescription('再听一遍最近一次的语音提醒')
        .onClick(() => {
          this.repeatLast();
        })

      Button('设置')
        .width('90%')
        .height(72)
        .fontSize(24)
        .backgroundColor('#F2F3F5')
        .fontColor('#0B0B0B')
        .accessibilityText('设置')
        .accessibilityDescription('登录账号、选择出行画像和定位方式')
        .onClick(() => {
          this.getUIContext().getRouter().pushUrl({ url: 'pages/Settings' });
        })

      Blank()

      Button('能力检测（开发用）')
        .width('90%')
        .height(56)
        .fontSize(18)
        .backgroundColor('#F2F3F5')
        .fontColor('#0B0B0B')
        .accessibilityText('能力检测，开发用')
        .onClick(() => {
          this.getUIContext().getRouter().pushUrl({ url: 'pages/ProbePage' });
        })
    }
    .width('100%')
    .height('100%')
    .padding({ top: 32, bottom: 24 })
  }
}
