// 单选按钮：选中时主色底、文字前加“✓”，读屏念“……，已选中”（颜色不单独表达含义）。
// 用组件而不用 @Builder：@Builder 按值传参时，选中状态变了界面不会刷新。
import { Palette } from './Palette';

@Component
export struct ChoiceButton {
  @Prop text: string = '';
  @Prop selected: boolean = false;
  @Prop buttonHeight: number = 64;
  onTap: () => void = () => {
  };

  build() {
    Button(this.selected ? `✓ ${this.text}` : this.text)
      .width('100%')
      .height(this.buttonHeight)
      .fontSize(22)
      .backgroundColor(this.selected ? Palette.PRIMARY : Palette.BUTTON_SECONDARY)
      .fontColor(this.selected ? Palette.ON_PRIMARY : Palette.TEXT)
      .accessibilityText(this.selected ? `${this.text}，已选中` : this.text)
      .onClick(() => {
        this.onTap();
      })
  }
}
