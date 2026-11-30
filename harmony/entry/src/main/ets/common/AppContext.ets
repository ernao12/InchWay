// 页面里取 UIAbility 的 context：EntryAbility 启动时放进 AppStorage（getContext(this) 自 API 18 起已弃用）。
import { common } from '@kit.AbilityKit';

export const ABILITY_CONTEXT_KEY: string = 'abilityContext';

export function appContext(): common.UIAbilityContext {
  return AppStorage.get<common.UIAbilityContext>(ABILITY_CONTEXT_KEY) as common.UIAbilityContext;
}
