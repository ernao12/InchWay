// 模拟器能力验证（规划 §7.5、docs/spikes/S1）。
// 打开应用时自动检测不需要授权的项目；定位和通知需要用户授权，由页面按钮触发。
// 每条结果都写进 hilog（标签 INCHWAY_PROBE），方便用 `hdc shell hilog -x | grep INCHWAY_PROBE` 汇总。
import { abilityAccessCtrl, common, Permissions } from '@kit.AbilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { textToSpeech } from '@kit.CoreSpeechKit';
import { vibrator } from '@kit.SensorServiceKit';
import { notificationManager } from '@kit.NotificationKit';
import { liveViewManager } from '@kit.LiveViewKit';
import { geoLocationManager } from '@kit.LocationKit';
import { camera } from '@kit.CameraKit';
import { mindSporeLite } from '@kit.MindSporeLiteKit';
import { call } from '@kit.TelephonyKit';
import { http } from '@kit.NetworkKit';
import { accessibility } from '@kit.AccessibilityKit';

export const PROBE_TAG: string = 'INCHWAY_PROBE';
const DOMAIN: number = 0x0001;

export const STATUS_OK: string = '可用';
export const STATUS_FAIL: string = '不可用';
export const STATUS_MANUAL: string = '需手动验证';

export class ProbeResult {
  id: string;
  name: string;
  status: string;
  detail: string;

  constructor(id: string, name: string, status: string, detail: string) {
    this.id = id;
    this.name = name;
    this.status = status;
    this.detail = detail;
  }
}

function hasSyscap(name: string): boolean {
  try {
    return canIUse(name);
  } catch (e) {
    return false;
  }
}

function describeError(err: BusinessError): string {
  if (err === undefined || err === null) {
    return '未知错误';
  }
  const code: string = err.code === undefined ? '' : `${err.code} `;
  return `错误 ${code}${err.message ?? ''}`.trim();
}

function withTimeout<T>(task: Promise<T>, ms: number, label: string): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const timer: number = setTimeout(() => {
      reject(new Error(`${label}超时（${ms} ms）`));
    }, ms);
    task.then((value: T) => {
      clearTimeout(timer);
      resolve(value);
    }).catch((e: Error) => {
      clearTimeout(timer);
      reject(e);
    });
  });
}

export function logResult(r: ProbeResult): void {
  hilog.info(DOMAIN, PROBE_TAG, '%{public}s', `${r.id}|${r.status}|${r.detail}`);
}

function probeForm(): ProbeResult {
  const ok: boolean = hasSyscap('SystemCapability.Ability.Form');
  return new ProbeResult('form', '服务卡片', ok ? STATUS_MANUAL : STATUS_FAIL,
    ok ? '系统支持卡片。长按桌面上的应用图标，添加 2×2“一键呼叫”卡片，点击卡片应能拉起本应用' : '系统不支持卡片能力');
}

function probeNotification(): ProbeResult {
  const name: string = '常驻通知';
  if (!hasSyscap('SystemCapability.Notification.Notification')) {
    return new ProbeResult('notification', name, STATUS_FAIL, '系统不支持通知能力');
  }
  try {
    const enabled: boolean = notificationManager.isNotificationEnabledSync();
    return new ProbeResult('notification', name, STATUS_MANUAL,
      `系统支持通知；本应用通知开关：${enabled ? '已开启' : '未开启'}。点“测试通知”验证`);
  } catch (e) {
    return new ProbeResult('notification', name, STATUS_MANUAL, `系统支持通知，但读取开关失败：${describeError(e as BusinessError)}`);
  }
}

async function probeLiveView(): Promise<ProbeResult> {
  const name: string = '实况窗';
  try {
    const enabled: boolean = await withTimeout(liveViewManager.isLiveViewEnabled(), 5000, '查询实况窗');
    return new ProbeResult('liveview', name, enabled ? STATUS_OK : STATUS_FAIL,
      enabled ? '实况窗开关已开启' : '接口能调用，但实况窗未开启或本应用没有权限（需在 AGC 申请），按计划降级为常驻通知');
  } catch (e) {
    return new ProbeResult('liveview', name, STATUS_FAIL, `接口不可用，按计划降级为常驻通知（${describeError(e as BusinessError)}）`);
  }
}

async function probeTts(): Promise<ProbeResult> {
  const name: string = '语音合成（TTS）';
  if (!hasSyscap('SystemCapability.AI.TextToSpeech')) {
    return new ProbeResult('tts', name, STATUS_FAIL, '系统不支持 Core Speech Kit 语音合成，按计划降级为预合成音频');
  }
  let engine: textToSpeech.TextToSpeechEngine | undefined = undefined;
  try {
    const extra: Record<string, Object> = { 'style': 'interaction-broadcast', 'locate': 'CN', 'name': 'InchWayProbe' };
    const params: textToSpeech.CreateEngineParams = { language: 'zh-CN', person: 0, online: 1, extraParams: extra };
    const created: textToSpeech.TextToSpeechEngine = await withTimeout(textToSpeech.createEngine(params), 8000, '创建语音引擎');
    engine = created;
    const done: Promise<string> = new Promise<string>((resolve, reject) => {
      const listener: textToSpeech.SpeakListener = {
        onStart: (requestId: string, response: textToSpeech.StartResponse) => {
        },
        onComplete: (requestId: string, response: textToSpeech.CompleteResponse) => {
          resolve('播报完成');
        },
        onStop: (requestId: string, response: textToSpeech.StopResponse) => {
        },
        onData: (requestId: string, audio: ArrayBuffer, response: textToSpeech.SynthesisResponse) => {
        },
        onError: (requestId: string, errorCode: number, errorMessage: string) => {
          reject(new Error(`${errorCode} ${errorMessage}`));
        }
      };
      created.setListener(listener);
      const speakExtra: Record<string, Object> = {
        'queueMode': 0, 'speed': 1, 'volume': 2, 'pitch': 1, 'languageContext': 'zh-CN',
        'audioType': 'pcm', 'soundChannel': 3, 'playType': 1
      };
      const speakParams: textToSpeech.SpeakParams = { requestId: 'inchway-probe-tts', extraParams: speakExtra };
      created.speak('寸步无碍，能力检测', speakParams);
    });
    const msg: string = await withTimeout(done, 10000, '语音播报');
    return new ProbeResult('tts', name, STATUS_OK, `${msg}（应能听到“寸步无碍，能力检测”）`);
  } catch (e) {
    return new ProbeResult('tts', name, STATUS_FAIL, `${describeError(e as BusinessError)}；按计划降级为预合成音频`);
  } finally {
    if (engine !== undefined) {
      try {
        engine.shutdown();
      } catch (e) {
        // 关闭失败不影响检测结果
      }
    }
  }
}

function probeAccessibility(): ProbeResult {
  const name: string = '屏幕朗读';
  if (!hasSyscap('SystemCapability.BarrierFree.Accessibility.Core')) {
    return new ProbeResult('a11y', name, STATUS_FAIL, '系统不支持无障碍框架');
  }
  try {
    const on: boolean = accessibility.isOpenAccessibilitySync();
    const guide: boolean = accessibility.isOpenTouchGuideSync();
    return new ProbeResult('a11y', name, STATUS_MANUAL,
      `无障碍服务：${on ? '开' : '关'}；触摸浏览（读屏）：${guide ? '开' : '关'}。在“设置 → 辅助功能”打开屏幕朗读后重新检测，并试着用读屏操作本页面`);
  } catch (e) {
    return new ProbeResult('a11y', name, STATUS_MANUAL, `读取无障碍状态失败：${describeError(e as BusinessError)}`);
  }
}

async function probeVibrator(): Promise<ProbeResult> {
  const name: string = '振动';
  if (!hasSyscap('SystemCapability.Sensors.MiscDevice')) {
    return new ProbeResult('vibrator', name, STATUS_FAIL, '系统不支持振动，界面上用振动波形提示代替');
  }
  try {
    const effect: vibrator.VibrateTime = { type: 'time', duration: 200 };
    const attr: vibrator.VibrateAttribute = { id: 0, usage: 'notification' };
    await withTimeout(vibrator.startVibration(effect, attr), 3000, '振动');
    return new ProbeResult('vibrator', name, STATUS_OK, '接口调用成功（模拟器没有体感，界面上用振动波形提示代替）');
  } catch (e) {
    return new ProbeResult('vibrator', name, STATUS_FAIL, `${describeError(e as BusinessError)}；界面上用振动波形提示代替`);
  }
}

function probeLocationSwitch(): ProbeResult {
  const name: string = '定位';
  if (!hasSyscap('SystemCapability.Location.Location.Core')) {
    return new ProbeResult('location', name, STATUS_FAIL, '系统不支持定位，改用轨迹回放');
  }
  try {
    const on: boolean = geoLocationManager.isLocationEnabled();
    return new ProbeResult('location', name, STATUS_MANUAL,
      `系统支持定位；位置开关：${on ? '开' : '关'}。点“获取定位”验证${on ? '' : '（会先弹出开启位置的提示）'}；模拟器还要在工具栏的位置设置里填一个虚拟坐标`);
  } catch (e) {
    return new ProbeResult('location', name, STATUS_MANUAL, `读取位置开关失败：${describeError(e as BusinessError)}`);
  }
}

function probeBackgroundTask(): ProbeResult {
  const ok: boolean = hasSyscap('SystemCapability.ResourceSchedule.BackgroundTaskManager.ContinuousTask');
  return new ProbeResult('bgtask', '后台长时任务', ok ? STATUS_MANUAL : STATUS_FAIL,
    ok ? '系统支持长时任务；后台持续定位在 W5 出行模式中实测' : '系统不支持长时任务，出行模式只能在前台运行');
}

function probeCamera(context: common.UIAbilityContext): ProbeResult {
  const name: string = '相机';
  if (!hasSyscap('SystemCapability.Multimedia.Camera.Core')) {
    return new ProbeResult('camera', name, STATUS_FAIL, '系统不支持相机，改用图片序列帧源');
  }
  try {
    const mgr: camera.CameraManager = camera.getCameraManager(context);
    const cams: Array<camera.CameraDevice> = mgr.getSupportedCameras();
    if (cams.length === 0) {
      return new ProbeResult('camera', name, STATUS_FAIL, '没有可用的相机设备，改用图片序列帧源');
    }
    const desc: string = cams.map((c: camera.CameraDevice) => `${c.cameraId}（位置 ${c.cameraPosition}）`).join('，');
    return new ProbeResult('camera', name, STATUS_OK, `发现 ${cams.length} 个相机：${desc}。实际取帧在 W6 验证`);
  } catch (e) {
    return new ProbeResult('camera', name, STATUS_FAIL, `${describeError(e as BusinessError)}；改用图片序列帧源`);
  }
}

function probeMindSpore(): ProbeResult {
  const name: string = '端侧推理（MindSpore Lite）';
  if (!hasSyscap('SystemCapability.AI.MindSporeLite')) {
    return new ProbeResult('mslite', name, STATUS_FAIL, '系统不支持 MindSpore Lite，改用 ArkTS 传统 CV');
  }
  try {
    const devs: mindSporeLite.NNRTDeviceDescription[] = mindSporeLite.getAllNNRTDeviceDescriptions() ?? [];
    const npu: string = devs.length > 0
      ? devs.map((d: mindSporeLite.NNRTDeviceDescription) => d.deviceName()).join('，')
      : '无（只能用 CPU）';
    return new ProbeResult('mslite', name, STATUS_OK, `系统支持 MindSpore Lite；NNRt 加速设备：${npu}。加载模型推理在 W4–W5 验证`);
  } catch (e) {
    return new ProbeResult('mslite', name, STATUS_OK, `系统支持 MindSpore Lite（查询 NNRt 设备失败：${describeError(e as BusinessError)}）`);
  }
}

function probeTelephony(): ProbeResult {
  const name: string = '拨号';
  if (!hasSyscap('SystemCapability.Telephony.CallManager')) {
    return new ProbeResult('call', name, STATUS_FAIL, '系统不支持通话，改为显示号码并复制');
  }
  try {
    const can: boolean = call.hasVoiceCapability();
    return new ProbeResult('call', name, can ? STATUS_OK : STATUS_FAIL,
      can ? '设备具备语音通话能力，可以跳转拨号盘' : '设备没有语音通话能力，改为显示号码并复制');
  } catch (e) {
    return new ProbeResult('call', name, STATUS_FAIL, `${describeError(e as BusinessError)}；改为显示号码并复制`);
  }
}

async function probeNetwork(): Promise<ProbeResult> {
  const name: string = '网络（HTTP）';
  const req: http.HttpRequest = http.createHttp();
  try {
    const opts: http.HttpRequestOptions = { method: http.RequestMethod.HEAD, connectTimeout: 6000, readTimeout: 6000 };
    const resp: http.HttpResponse = await withTimeout(req.request('https://www.huawei.com', opts), 10000, 'HTTP 请求');
    return new ProbeResult('network', name, STATUS_OK, `访问 https://www.huawei.com 返回 ${resp.responseCode}`);
  } catch (e) {
    return new ProbeResult('network', name, STATUS_FAIL, describeError(e as BusinessError));
  } finally {
    req.destroy();
  }
}

/** 不需要用户授权的检测项，按顺序执行，每出一个结果就回调一次。 */
export async function runAutoProbes(context: common.UIAbilityContext, onResult: (r: ProbeResult) => void): Promise<void> {
  const report = (r: ProbeResult): void => {
    logResult(r);
    onResult(r);
  };
  report(probeForm());
  report(probeNotification());
  report(await probeLiveView());
  report(await probeTts());
  report(probeAccessibility());
  report(await probeVibrator());
  report(probeLocationSwitch());
  report(probeBackgroundTask());
  report(probeCamera(context));
  report(probeMindSpore());
  report(probeTelephony());
  report(await probeNetwork());
  hilog.info(DOMAIN, PROBE_TAG, '%{public}s', 'done|自动检测完成');
}

/** 需要用户授权：申请定位权限后获取一次位置。 */
export async function probeLocationFix(context: common.UIAbilityContext): Promise<ProbeResult> {
  const name: string = '定位';
  try {
    const atManager: abilityAccessCtrl.AtManager = abilityAccessCtrl.createAtManager();
    const perms: Array<Permissions> = ['ohos.permission.APPROXIMATELY_LOCATION', 'ohos.permission.LOCATION'];
    const grant = await atManager.requestPermissionsFromUser(context, perms);
    const ok: boolean = grant.authResults.every((r: number) => r === 0);
    if (!ok) {
      return new ProbeResult('location', name, STATUS_FAIL, '没有获得定位权限');
    }
    // 有权限但系统位置开关关着时，系统不会返回位置：先弹出系统的“开启位置”提示
    if (!geoLocationManager.isLocationEnabled()) {
      const turnedOn: boolean = await atManager.requestGlobalSwitch(context, abilityAccessCtrl.SwitchType.LOCATION);
      if (!turnedOn) {
        return new ProbeResult('location', name, STATUS_FAIL, '位置开关没有打开：在弹出的提示里允许，或下拉控制中心打开“位置”');
      }
    }
    const request: geoLocationManager.CurrentLocationRequest = {
      priority: geoLocationManager.LocationRequestPriority.FIRST_FIX,
      scenario: geoLocationManager.LocationRequestScenario.UNSET,
      maxAccuracy: 0,
      timeoutMs: 10000
    };
    const loc: geoLocationManager.Location = await withTimeout(geoLocationManager.getCurrentLocation(request), 15000, '获取定位');
    return new ProbeResult('location', name, STATUS_OK,
      `定位成功：${loc.latitude.toFixed(5)}, ${loc.longitude.toFixed(5)}，精度约 ${Math.round(loc.accuracy)} m（WGS-84）`);
  } catch (e) {
    const err: BusinessError = e as BusinessError;
    let hint: string = '改用轨迹回放';
    if (err.code === 3301100) {
      hint = '位置开关没有打开，下拉控制中心打开“位置”后重试';
    } else if (err.code === 3301200) {
      hint = '拿不到位置：模拟器要先在工具栏的位置设置里填一个虚拟坐标';
    }
    return new ProbeResult('location', name, STATUS_FAIL, `${describeError(err)}；${hint}`);
  }
}

/** 需要用户授权：请求开启通知后发一条测试通知。 */
export async function probeNotificationPublish(context: common.UIAbilityContext): Promise<ProbeResult> {
  const name: string = '常驻通知';
  try {
    await notificationManager.requestEnableNotification(context);
    const request: notificationManager.NotificationRequest = {
      id: 1001,
      content: {
        notificationContentType: notificationManager.ContentType.NOTIFICATION_CONTENT_BASIC_TEXT,
        normal: {
          title: '寸步无碍',
          text: '前方约 20 米：盲道被单车占压（测试通知）'
        }
      }
    };
    await notificationManager.publish(request);
    return new ProbeResult('notification', name, STATUS_OK, '测试通知已发出，请下拉通知栏查看');
  } catch (e) {
    return new ProbeResult('notification', name, STATUS_FAIL, describeError(e as BusinessError));
  }
}
