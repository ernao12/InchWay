// 分区卡片：标题 + 说明 + 内容。各页面统一用它分组，读屏按“标题 → 说明 → 内容”的顺序朗读。
import { Palette } from './Palette';

@Component
export struct GroupCard {
  @Prop title: string = '';
  @Prop note: string = '';
  @BuilderParam content: () => void = this.empty;

  @Builder
  empty() {
  }

  build() {
    Column({ space: 12 }) {
      Text(this.title)
        .fontSize(20)
        .fontWeight(FontWeight.Bold)
        .fontColor(Palette.TEXT)
        .width('100%')
        .accessibilityLevel('yes')
      if (this.note.length > 0) {
        Text(this.note)
          .fontSize(15)
          .fontColor(Palette.TEXT_SECONDARY)
          .width('100%')
      }
      this.content()
    }
    .width('100%')
    .padding(16)
    .borderRadius(16)
    .backgroundColor(Palette.SURFACE)
  }
}
