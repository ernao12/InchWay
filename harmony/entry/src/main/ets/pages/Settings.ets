// 设置：服务器地址、登录、出行画像、定位方式。密码只用来换令牌，不保存。
import { appContext } from '../common/AppContext';
import { AppSettings, DEFAULT_BASE_URL } from '../common/AppSettings';
import { TravelProfile } from '../common/Models';
import { ApiError, login } from '../net/ApiClient';

@Entry
@Component
struct Settings {
  @State baseUrl: string = DEFAULT_BASE_URL;
  @State username: string = '';
  @State password: string = '';
  @State profile: TravelProfile = 'VI';
  @State useReplay: boolean = true;
  @State loggedInAs: string = '';
  @State busy: boolean = false;
  @State message: string = '';

  private settings: AppSettings = new AppSettings();

  async aboutToAppear(): Promise<void> {
    this.settings = await AppSettings.load(appContext());
    this.baseUrl = this.settings.baseUrl;
    this.username = this.settings.username;
    this.profile = this.settings.profile;
    this.useReplay = this.settings.useReplay;
    this.loggedInAs = this.settings.token.length > 0 ? this.settings.username : '';
  }

  private async save(): Promise<void> {
    this.settings.baseUrl = this.baseUrl.trim();
    this.settings.profile = this.profile;
    this.settings.useReplay = this.useReplay;
    await this.settings.save();
  }

  private async doLogin(): Promise<void> {
    if (this.username.trim().length === 0 || this.password.length === 0) {
      this.message = '请填写用户名和密码';
      return;
    }
    this.busy = true;
    this.message = '';
    try {
      const token: string = await login(this.baseUrl.trim(), this.username.trim(), this.password);
      this.settings.token = token;
      this.settings.username = this.username.trim();
      await this.save();
      this.password = '';
      this.loggedInAs = this.settings.username;
      this.message = '登录成功';
      this.getUIContext().getPromptAction().showToast({ message: '登录成功' });
    } catch (e) {
      this.message = e instanceof ApiError ? `登录失败：${(e as ApiError).message}` : `登录失败：${e}`;
    } finally {
      this.busy = false;
    }
  }

  build() {
    Scroll() {
      Column({ space: 16 }) {
        Row() {
          Button('返回')
            .height(48)
            .fontSize(18)
            .backgroundColor('#F2F3F5')
            .fontColor('#0B0B0B')
            .accessibilityText('返回首页')
            .onClick(async () => {
              await this.save();
              this.getUIContext().getRouter().back();
            })
          Text('设置')
            .fontSize(22)
            .fontWeight(FontWeight.Bold)
            .margin({ left: 12 })
        }
        .width('100%')

        Text(this.loggedInAs.length > 0 ? `当前账号：${this.loggedInAs}` : '还没登录')
          .fontSize(18)
          .width('100%')

        Text('服务器地址').fontSize(16).width('100%')
        TextInput({ text: this.baseUrl, placeholder: DEFAULT_BASE_URL })
          .height(56)
          .fontSize(16)
          .accessibilityText('服务器地址')
          .onChange((v: string) => {
            this.baseUrl = v;
          })

        Text('用户名').fontSize(16).width('100%')
        TextInput({ text: this.username, placeholder: '用户名' })
          .height(56)
          .fontSize(18)
          .accessibilityText('用户名')
          .onChange((v: string) => {
            this.username = v;
          })

        Text('密码').fontSize(16).width('100%')
        TextInput({ text: this.password, placeholder: '密码' })
          .type(InputType.Password)
          .height(56)
          .fontSize(18)
          .accessibilityText('密码')
          .onChange((v: string) => {
            this.password = v;
          })

        Button(this.busy ? '登录中…' : '登录')
          .width('100%')
          .height(72)
          .fontSize(24)
          .enabled(!this.busy)
          .accessibilityText('登录')
          .onClick(() => {
            this.doLogin();
          })

        if (this.message.length > 0) {
          Text(this.message)
            .fontSize(16)
            .fontColor(this.message === '登录成功' ? '#006300' : '#B42318')
            .width('100%')
        }

        Text('出行画像').fontSize(16).width('100%')
        Row({ space: 12 }) {
          Button(this.profile === 'VI' ? '✓ 视障' : '视障')
            .layoutWeight(1)
            .height(72)
            .fontSize(22)
            .backgroundColor(this.profile === 'VI' ? '#1C5CAB' : '#F2F3F5')
            .fontColor(this.profile === 'VI' ? '#FFFFFF' : '#0B0B0B')
            .accessibilityText(this.profile === 'VI' ? '视障，已选中' : '视障')
            .onClick(() => {
              this.profile = 'VI';
              this.save();
            })
          Button(this.profile === 'WC' ? '✓ 轮椅' : '轮椅')
            .layoutWeight(1)
            .height(72)
            .fontSize(22)
            .backgroundColor(this.profile === 'WC' ? '#1C5CAB' : '#F2F3F5')
            .fontColor(this.profile === 'WC' ? '#FFFFFF' : '#0B0B0B')
            .accessibilityText(this.profile === 'WC' ? '轮椅，已选中' : '轮椅')
            .onClick(() => {
              this.profile = 'WC';
              this.save();
            })
        }
        .width('100%')

        Row() {
          Text('用轨迹回放代替实时定位（模拟器用）')
            .fontSize(18)
            .layoutWeight(1)
          Toggle({ type: ToggleType.Switch, isOn: this.useReplay })
            .accessibilityText('用轨迹回放代替实时定位')
            .onChange((on: boolean) => {
              this.useReplay = on;
              this.save();
            })
        }
        .width('100%')
        .height(64)
      }
      .width('90%')
      .padding({ top: 16, bottom: 32 })
    }
    .width('100%')
    .height('100%')
    .align(Alignment.Top)
  }
}
