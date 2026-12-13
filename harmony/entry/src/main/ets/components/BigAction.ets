// 首页大按钮：标题 + 一行说明，整块都能点（规划 §7.5 无障碍规范：主操作按钮宽满、高 ≥ 96 vp）。
// 读屏念标题，说明作为提示（accessibilityDescription）；颜色只是辅助，按钮上总有文字。
import { Palette } from './Palette';

@Component
export struct BigAction {
  @Prop title: string = '';
  @Prop subtitle: string = '';
  @Prop color: string = Palette.PRIMARY;
  @Prop textColor: string = Palette.ON_PRIMARY;
  @Prop actionHeight: number = 104;
  onTap: () => void = () => {
  };

  build() {
    Button({ type: ButtonType.Normal, stateEffect: true }) {
      Column({ space: 4 }) {
        Text(this.title)
          .fontSize(30)
          .fontWeight(FontWeight.Bold)
          .fontColor(this.textColor)
        if (this.subtitle.length > 0) {
          Text(this.subtitle)
            .fontSize(16)
            .fontColor(this.textColor)
            .maxLines(2)
            .textOverflow({ overflow: TextOverflow.Ellipsis })
        }
      }
      .width('100%')
      .alignItems(HorizontalAlign.Start)
      .padding({ left: 20, right: 20 })
    }
    .width('100%')
    .height(this.actionHeight)
    .borderRadius(20)
    .backgroundColor(this.color)
    .accessibilityText(this.title)
    .accessibilityDescription(this.subtitle)
    .onClick(() => {
      this.onTap();
    })
  }
}
