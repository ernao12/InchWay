// 振动波形条：模拟器没有振动体感，界面上画出振动模式（也方便录演示视频）。读屏念“振动：长振 1 次”。
import { describePattern } from '../feedback/Haptics';

@Component
export struct Waveform {
  @Prop pattern: number[] = [];

  build() {
    Row({ space: 0 }) {
      ForEach(this.pattern, (ms: number, index: number) => {
        Column()
          .width(Math.max(4, ms / 10))
          .height(index % 2 === 0 ? 28 : 4)
          .backgroundColor(index % 2 === 0 ? '#1C5CAB' : '#E1E0D9')
          .borderRadius(2)
      }, (ms: number, index: number) => `${index}-${ms}`)
    }
    .height(32)
    .alignItems(VerticalAlign.Center)
    .accessibilityGroup(true)
    .accessibilityText(`振动：${describePattern(this.pattern)}`)
  }
}
