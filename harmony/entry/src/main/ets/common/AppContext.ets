// 页面里取 UIAbility 的 context：EntryAbility 启动时放进 AppStorage（getContext(this) 自 API 18 起已弃用）。
import { common } from '@kit.AbilityKit';

export const ABILITY_CONTEXT_KEY: string = 'abilityContext';
/** 桌面卡片点“呼叫志愿者”的时间戳（AppStorage）。 */
export const CARD_CALL_KEY: string = 'cardCallAt';

export function appContext(): common.UIAbilityContext {
  return AppStorage.get<common.UIAbilityContext>(ABILITY_CONTEXT_KEY) as common.UIAbilityContext;
}
