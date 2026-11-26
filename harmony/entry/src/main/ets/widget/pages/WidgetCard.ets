// 2×2“一键呼叫”卡片：一个大按钮 + 一行状态。点击通过 router 事件拉起应用并带上 action 参数。
let storage = new LocalStorage();

@Entry(storage)
@Component
struct WidgetCard {
  @LocalStorageProp('status') status: string = '附近志愿者：演示数据';

  build() {
    Column({ space: 6 }) {
      Button('呼叫志愿者')
        .width('100%')
        .layoutWeight(1)
        .fontSize(18)
        .fontWeight(FontWeight.Bold)
        .accessibilityText('呼叫志愿者')
        .accessibilityDescription('打开寸步无碍并发起求助，目前是演示')
        .onClick(() => {
          postCardAction(this, {
            action: 'router',
            abilityName: 'EntryAbility',
            params: {
              action: 'callVolunteer'
            }
          });
        })
      Text(this.status)
        .fontSize(12)
        .maxLines(1)
        .textOverflow({ overflow: TextOverflow.Ellipsis })
    }
    .width('100%')
    .height('100%')
    .padding(10)
  }
}
