// 拨打紧急联系人（FR-H12）：拉起系统拨号界面并填好号码，由用户确认拨出，应用自己不拨号。
// 设备没有通话能力（模拟器、平板）或拉起失败时，把号码复制到剪贴板，再由调用方念出号码。号码不发往服务器。
import { BusinessError, pasteboard } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { call } from '@kit.TelephonyKit';

/** DIALER：已拉起拨号界面；COPIED：不能拨号，号码已复制；FAILED：都没成功。 */
export type DialResult = 'DIALER' | 'COPIED' | 'FAILED';

export async function dialOrCopy(phone: string): Promise<DialResult> {
  try {
    if (canIUse('SystemCapability.Applications.Contacts') && call.hasVoiceCapability()) {
      await call.makeCall(phone);
      return 'DIALER';
    }
  } catch (e) {
    const err: BusinessError = e as BusinessError;
    hilog.warn(0x0001, 'INCHWAY', 'makeCall failed: %{public}d %{public}s', err.code, err.message);
  }
  try {
    const data: pasteboard.PasteData = pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN, phone);
    await pasteboard.getSystemPasteboard().setData(data);
    return 'COPIED';
  } catch (e) {
    const err: BusinessError = e as BusinessError;
    hilog.warn(0x0001, 'INCHWAY', 'copy phone failed: %{public}d %{public}s', err.code, err.message);
    return 'FAILED';
  }
}
