// 锁屏持续提示（FR-H03，规划 §7.5“锁屏提示”）：AlertPresenter 接口（show / update / clear）+ 三个实现，启动时按能力选：
//   LiveViewPresenter：系统支持实况窗、且 isLiveViewEnabled() 为真时启用（应用要在 AGC 申请实况窗权限）；
//   NotificationPresenter：常驻通知，内容与实况窗一致（模拟器上可用）；
//   InAppPresenter：只在应用内显示（出行页的“最近一次提醒”卡片本来就有），上面两个都不行时用。
// 实况窗发不出去时自动降级为常驻通知。更新频率由调用方控制（最多每 5 秒一次）。
import { common, wantAgent, WantAgent } from '@kit.AbilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { liveViewManager } from '@kit.LiveViewKit';
import { notificationManager } from '@kit.NotificationKit';
import { hilog } from '@kit.PerformanceAnalysisKit';

const DOMAIN: number = 0x0001;
const BUNDLE: string = 'com.inchway.assist';
const NOTIFICATION_ID: number = 2001;
const LIVE_VIEW_ID: number = 2002;

export interface AlertPresenter {
  /** 给界面看的名字，如“常驻通知”。 */
  label(): string;
  show(title: string, text: string): Promise<void>;
  update(title: string, text: string): Promise<void>;
  clear(): Promise<void>;
}

function hasSyscap(name: string): boolean {
  try {
    return canIUse(name);
  } catch (e) {
    return false;
  }
}

/** 点通知或实况窗时打开应用首页；后台长时任务也要用它。 */
export async function openAppAgent(): Promise<WantAgent | undefined> {
  try {
    const info: wantAgent.WantAgentInfo = {
      wants: [{ bundleName: BUNDLE, abilityName: 'EntryAbility' }],
      actionType: wantAgent.OperationType.START_ABILITY,
      requestCode: 0,
      actionFlags: [wantAgent.WantAgentFlags.UPDATE_PRESENT_FLAG]
    };
    return await wantAgent.getWantAgent(info);
  } catch (e) {
    const err: BusinessError = e as BusinessError;
    hilog.warn(DOMAIN, 'INCHWAY', 'wantAgent failed: %{public}d %{public}s', err.code, err.message);
    return undefined;
  }
}

/** 常驻通知：同一个 id 重新发布即更新，不响铃（服务提醒类）。 */
export class NotificationPresenter implements AlertPresenter {
  private context: common.UIAbilityContext;
  private agent: WantAgent | undefined = undefined;

  constructor(context: common.UIAbilityContext) {
    this.context = context;
  }

  label(): string {
    return '常驻通知';
  }

  async show(title: string, text: string): Promise<void> {
    try {
      await notificationManager.requestEnableNotification(this.context);
    } catch (e) {
      // 用户拒绝或已开启都会走到这里之外的分支；发布失败时下面会记录
    }
    this.agent = await openAppAgent();
    await this.publish(title, text);
  }

  async update(title: string, text: string): Promise<void> {
    await this.publish(title, text);
  }

  async clear(): Promise<void> {
    try {
      await notificationManager.cancel(NOTIFICATION_ID);
    } catch (e) {
      // 已经没有这条通知
    }
  }

  private async publish(title: string, text: string): Promise<void> {
    const request: notificationManager.NotificationRequest = {
      id: NOTIFICATION_ID,
      notificationSlotType: notificationManager.SlotType.SERVICE_INFORMATION,
      content: {
        notificationContentType: notificationManager.ContentType.NOTIFICATION_CONTENT_BASIC_TEXT,
        normal: { title: title, text: text }
      },
      wantAgent: this.agent,
      tapDismissed: false
    };
    try {
      await notificationManager.publish(request);
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(DOMAIN, 'INCHWAY', 'notification failed: %{public}d %{public}s', err.code, err.message);
    }
  }
}

/** 实况窗：发不出去（多半是没有 AGC 权限）时改用常驻通知。 */
export class LiveViewPresenter implements AlertPresenter {
  private fallback: NotificationPresenter;
  private usingFallback: boolean = false;
  private agent: WantAgent | undefined = undefined;
  private sequence: number = 0;

  constructor(context: common.UIAbilityContext) {
    this.fallback = new NotificationPresenter(context);
  }

  label(): string {
    return this.usingFallback ? '常驻通知（实况窗不可用）' : '实况窗';
  }

  async show(title: string, text: string): Promise<void> {
    this.agent = await openAppAgent();
    try {
      await liveViewManager.startLiveView(this.build(title, text));
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(DOMAIN, 'INCHWAY', 'live view failed, fallback: %{public}d %{public}s', err.code, err.message);
      this.usingFallback = true;
      await this.fallback.show(title, text);
    }
  }

  async update(title: string, text: string): Promise<void> {
    if (this.usingFallback) {
      await this.fallback.update(title, text);
      return;
    }
    try {
      await liveViewManager.updateLiveView(this.build(title, text));
    } catch (e) {
      this.usingFallback = true;
      await this.fallback.show(title, text);
    }
  }

  async clear(): Promise<void> {
    if (this.usingFallback) {
      await this.fallback.clear();
      return;
    }
    try {
      await liveViewManager.stopLiveView(this.build('寸步无碍', '出行已结束'));
    } catch (e) {
      // 已经结束
    }
  }

  private build(title: string, text: string): liveViewManager.LiveView {
    this.sequence++;
    const content: liveViewManager.RichText = { text: text };
    const primary: liveViewManager.PrimaryData = {
      title: title,
      content: [content],
      keepTime: 0,
      clickAction: this.agent
    };
    const data: liveViewManager.LiveViewData = { primary: primary };
    const view: liveViewManager.LiveView = {
      id: LIVE_VIEW_ID,
      event: 'NAVIGATION',
      sequence: this.sequence,
      liveViewData: data
    };
    return view;
  }
}

/** 只在应用内显示：出行页的提醒卡片本来就有，这里什么都不用做。 */
export class InAppPresenter implements AlertPresenter {
  label(): string {
    return '仅应用内';
  }

  async show(title: string, text: string): Promise<void> {
  }

  async update(title: string, text: string): Promise<void> {
  }

  async clear(): Promise<void> {
  }
}

/** 按系统能力选择：实况窗 → 常驻通知 → 仅应用内。 */
export async function choosePresenter(context: common.UIAbilityContext): Promise<AlertPresenter> {
  if (hasSyscap('SystemCapability.LiveView.LiveViewService')) {
    try {
      if (await liveViewManager.isLiveViewEnabled()) {
        return new LiveViewPresenter(context);
      }
    } catch (e) {
      // 接口不可用：往下降级
    }
  }
  if (hasSyscap('SystemCapability.Notification.Notification')) {
    return new NotificationPresenter(context);
  }
  return new InAppPresenter();
}
