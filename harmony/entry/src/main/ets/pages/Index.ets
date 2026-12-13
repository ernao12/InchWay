// 首页（规划 §7.5 Home）：单列大按钮，朗读顺序等于视觉顺序；内容多时可以滚动。
// 顶部状态卡片说明登录状态、出行画像、定位方式和提醒距离；“重复播报”按钮上直接显示最近一次播报的内容。
import { appContext, CARD_CALL_KEY } from '../common/AppContext';
import { AppSettings } from '../common/AppSettings';
import { BigAction } from '../components/BigAction';
import { Palette } from '../components/Palette';
import { LAST_SPOKEN_KEY, Speaker } from '../feedback/Speaker';


@Entry
@Component
struct Index {
  @State whoText: string = '正在读取设置…';
  @State modeText: string = '';
  @State loggedIn: boolean = true;
  /** 最近一次播报的文字（Speaker 写入 AppStorage）。 */
  @StorageProp(LAST_SPOKEN_KEY) lastSpoken: string = '';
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
    this.speaker.speak(this.lastSpoken.length > 0 ? this.lastSpoken : '还没有播报过内容');
  }

  onPageShow(): void {
    this.refreshStatus();
    this.onCardCall();
  }

  onCardCall(): void {
    if (this.cardCallAt > this.handledCardCall) {
      this.handledCardCall = this.cardCallAt;
      this.open('pages/HelpCall', true);
    }
  }

  /** 打开页面；页面栈满或正在跳转时打不开，用户可以再点一次。 */
  private open(url: string, autoStart: boolean = false): void {
    try {
      if (autoStart) {
        this.getUIContext().getRouter().pushUrl({ url: url, params: { autoStart: true } });
      } else {
        this.getUIContext().getRouter().pushUrl({ url: url });
      }
    } catch (e) {
      // 忽略：界面没有变化，用户会再点
    }
  }

  private async refreshStatus(): Promise<void> {
    const s: AppSettings = await AppSettings.load(appContext());
    this.loggedIn = s.token.length > 0;
    this.whoText = this.loggedIn ? `已登录：${s.username}` : '还没登录：先到设置里登录，才能拉取附近的障碍';
    const profile: string = s.profile === 'VI' ? '视障' : '轮椅';
    const source: string = s.useReplay ? '轨迹回放' : '实时定位';
    this.modeText = `出行画像：${profile} · 定位：${source} · 第一次提醒 ${s.firstAlertM()} 米`;
  }

  build() {
    Scroll() {
      Column({ space: 16 }) {
        Text('寸步无碍')
          .fontSize(34)
          .fontWeight(FontWeight.Bold)
          .fontColor(Palette.TEXT)
          .width('100%')
          .accessibilityLevel('yes')

        Column({ space: 6 }) {
          Text(this.whoText)
            .fontSize(18)
            .fontWeight(FontWeight.Medium)
            .fontColor(this.loggedIn ? Palette.TEXT : Palette.ERROR)
            .width('100%')
          if (this.modeText.length > 0) {
            Text(this.modeText)
              .fontSize(15)
              .fontColor(Palette.TEXT_SECONDARY)
              .width('100%')
          }
        }
        .width('100%')
        .padding(16)
        .borderRadius(16)
        .backgroundColor(Palette.SURFACE)
        .accessibilityGroup(true)

        BigAction({
          title: '开始出行', subtitle: '前方有障碍时用语音和振动提醒', actionHeight: 112, onTap: () => {
            this.open('pages/Travel');
          }
        })
        BigAction({
          title: '盲道引导', subtitle: '用相机认盲道，走偏时提醒', color: Palette.TACTILE, onTap: () => {
            this.open('pages/TactileGuide');
          }
        })
        BigAction({
          title: '红绿灯辅助', subtitle: '灯色变化时提醒，仅供参考', color: Palette.LIGHT_ASSIST, actionHeight: 96,
          onTap: () => {
            this.open('pages/TrafficLight');
          }
        })
        BigAction({
          title: '呼叫志愿者', subtitle: '3 秒内可以取消；没人接单时可拨紧急联系人', color: Palette.HELP,
          actionHeight: 112, onTap: () => {
            this.open('pages/HelpCall');
          }
        })
        BigAction({
          title: '重复播报',
          subtitle: this.lastSpoken.length > 0 ? `最近：${this.lastSpoken}` : '还没有播报过内容',
          color: Palette.NEUTRAL_DARK,
          onTap: () => {
            this.repeatLast();
          }
        })

        Button('设置')
          .width('100%')
          .height(64)
          .fontSize(24)
          .backgroundColor(Palette.SURFACE)
          .fontColor(Palette.TEXT)
          .accessibilityText('设置')
          .accessibilityDescription('登录账号，选择出行画像，调整语速、振动和提醒距离，填写紧急联系人')
          .onClick(() => {
            this.open('pages/Settings');
          })

        Button('能力检测（开发用）')
          .width('100%')
          .height(48)
          .fontSize(16)
          .backgroundColor(Palette.PAGE)
          .fontColor(Palette.TEXT_SECONDARY)
          .borderWidth(1)
          .borderColor(Palette.BUTTON_SECONDARY)
          .accessibilityText('能力检测，开发用')
          .onClick(() => {
            this.open('pages/ProbePage');
          })
      }
      .width('92%')
      .padding({ top: 24, bottom: 24 })
    }
    .width('100%')
    .height('100%')
    .align(Alignment.Top)
    .backgroundColor(Palette.PAGE)
  }
}
