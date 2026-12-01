// 出行模式的后台定位长时任务（规划 §7.5“后台定位”）：开始出行时申请 location 类型的长时任务，结束出行立即停止。
// module.json5 里声明了 backgroundModes: location 和 KEEP_BACKGROUND_RUNNING 权限。申请失败时界面提示保持前台。
import { common } from '@kit.AbilityKit';
import { backgroundTaskManager } from '@kit.BackgroundTasksKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { openAppAgent } from '../presenter/AlertPresenter';

export async function startLocationTask(context: common.UIAbilityContext): Promise<boolean> {
  const agent = await openAppAgent();
  if (agent === undefined) {
    return false;
  }
  try {
    await backgroundTaskManager.startBackgroundRunning(context, backgroundTaskManager.BackgroundMode.LOCATION, agent);
    return true;
  } catch (e) {
    const err: BusinessError = e as BusinessError;
    hilog.warn(0x0001, 'INCHWAY', 'background task failed: %{public}d %{public}s', err.code, err.message);
    return false;
  }
}

export async function stopLocationTask(context: common.UIAbilityContext): Promise<void> {
  try {
    await backgroundTaskManager.stopBackgroundRunning(context);
  } catch (e) {
    // 没有在运行的长时任务
  }
}
