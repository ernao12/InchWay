import { AbilityConstant, ConfigurationConstant, UIAbility, Want } from '@kit.AbilityKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { window } from '@kit.ArkUI';
import { PROBE_TAG } from '../probe/CapabilityProbe';
import { ABILITY_CONTEXT_KEY, CARD_CALL_KEY } from '../common/AppContext';

const DOMAIN = 0x0000;

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    try {
      this.context.getApplicationContext().setColorMode(ConfigurationConstant.ColorMode.COLOR_MODE_NOT_SET);
    } catch (err) {
      hilog.error(DOMAIN, 'testTag', 'Failed to set colorMode. Cause: %{public}s', JSON.stringify(err));
    }
    AppStorage.setOrCreate(ABILITY_CONTEXT_KEY, this.context);
    this.handleCardWant(want);
    hilog.info(DOMAIN, 'testTag', '%{public}s', 'Ability onCreate');
  }

  onNewWant(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    this.handleCardWant(want);
  }

  /** 桌面卡片通过 router 事件拉起应用时，参数放在 want.parameters.params（JSON 字符串）里。 */
  private handleCardWant(want: Want): void {
    const params: Record<string, Object> | undefined = want.parameters;
    if (params === undefined) {
      return;
    }
    let action: string = '';
    const raw: Object | undefined = params['params'];
    if (typeof raw === 'string') {
      try {
        const parsed = JSON.parse(raw as string) as Record<string, Object>;
        const a: Object | undefined = parsed['action'];
        if (typeof a === 'string') {
          action = a as string;
        }
      } catch (e) {
        hilog.warn(DOMAIN, PROBE_TAG, '%{public}s', 'card|无法解析卡片参数');
      }
    }
    if (action === '') {
      return;
    }
    const label: string = action === 'callVolunteer' ? '呼叫志愿者' : action;
    AppStorage.setOrCreate<string>('cardAction', label);
    if (action === 'callVolunteer') {
      // 首页监听这个时间戳，变化时打开求助页并直接开始倒计时
      AppStorage.setOrCreate<number>(CARD_CALL_KEY, Date.now());
    }
    hilog.info(DOMAIN, PROBE_TAG, '%{public}s', `card|${action}|已从桌面卡片拉起`);
  }

  onDestroy(): void {
    hilog.info(DOMAIN, 'testTag', '%{public}s', 'Ability onDestroy');
  }

  onWindowStageCreate(windowStage: window.WindowStage): void {
    // Main window is created, set main page for this ability
    hilog.info(DOMAIN, 'testTag', '%{public}s', 'Ability onWindowStageCreate');

    windowStage.loadContent('pages/Index', (err) => {
      if (err.code) {
        hilog.error(DOMAIN, 'testTag', 'Failed to load the content. Cause: %{public}s', JSON.stringify(err));
        return;
      }
      hilog.info(DOMAIN, 'testTag', 'Succeeded in loading the content.');
    });
  }

  onWindowStageDestroy(): void {
    // Main window is destroyed, release UI related resources
    hilog.info(DOMAIN, 'testTag', '%{public}s', 'Ability onWindowStageDestroy');
  }

  onForeground(): void {
    // Ability has brought to foreground
    hilog.info(DOMAIN, 'testTag', '%{public}s', 'Ability onForeground');
  }

  onBackground(): void {
    // Ability has back to background
    hilog.info(DOMAIN, 'testTag', '%{public}s', 'Ability onBackground');
  }
}
