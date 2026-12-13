# 鸿蒙原生端（视障与行动障碍者辅助）

ArkTS，Stage 模型，单个 entry 模块按目录分层（规划 §7.5）。目标 SDK 6.1.1（API 24），兼容到 5.0.0（API 12）。

```text
entry/src/main/ets/
├─ entryability/   # EntryAbility：启动时把 context 放进 AppStorage；承接桌面卡片的 router 事件
├─ presenter/      # AlertPresenter 锁屏提示：实况窗 / 常驻通知 / 仅应用内
├─ pages/          # Index 首页、Travel 出行模式、HelpCall 呼叫志愿者、Settings 设置、ProbePage 能力检测（开发用）
├─ alert/          # 预警引擎（纯逻辑，有单测）：Geo 距离方位、Phrases 文案与振动词汇表、AlertEngine
├─ sensors/        # LocationSource：GnssLocationSource 实时定位、ReplayLocationSource 轨迹回放（1 Hz 插值）
├─ feedback/       # Speaker（读屏开着走无障碍播报，关着用语音合成）、Haptics（振动模式）
├─ components/     # Waveform 振动波形条（模拟器没有振动体感时用它表示）
├─ net/            # ApiClient：统一响应拆包、登录、附近事件
├─ common/         # 数据结构、设置（preferences）、AppContext
├─ probe/          # W0 模拟器能力检测
└─ widget/         # 2×2 服务卡片“呼叫志愿者”（W0 版本，求助接口上线后接通）
```

## 构建与单测

在仓库根目录的 Git Bash 里执行（DevEco Studio 装在 `D:\DevEco Studio`）：

```bash
cd harmony
# 构建：没有签名配置时跳过签名，产出 entry/build/default/outputs/default/entry-default-unsigned.hap
DEVECO_SDK_HOME="D:\\DevEco Studio\\sdk" "/d/DevEco Studio/tools/node/node.exe" \
  "/d/DevEco Studio/tools/hvigor/bin/hvigorw.js" --mode module -p module=entry@default \
  -p product=default -p buildMode=debug assembleHap --no-daemon
# 本地单测（Hypium，不用模拟器）：结果在 entry/.test/default/intermediates/test/coverage_data/test_result.txt
DEVECO_SDK_HOME="D:\\DevEco Studio\\sdk" "/d/DevEco Studio/tools/node/node.exe" \
  "/d/DevEco Studio/tools/hvigor/bin/hvigorw.js" --mode module -p module=entry@default \
  -p product=default test --no-daemon
```

## 在模拟器上跑

1. 在 DevEco Studio 的 Device Manager 里启动模拟器（命令行启动会卡住）。
2. 启动后端（`backend` 用开发库；界面联调用 `backend-testdb`，见 `.claude/launch.json`）。
3. 安装并把模拟器里的 8080 端口转到电脑上后端的 18080（应用默认的服务器地址是模拟器里的 `http://127.0.0.1:8080/api/v1`）：

   ```bash
   HDC="/d/DevEco Studio/sdk/default/openharmony/toolchains/hdc.exe"
   "$HDC" install -r harmony/entry/build/default/outputs/default/entry-default-unsigned.hap
   "$HDC" rport tcp:8080 tcp:18080
   "$HDC" shell aa start -a EntryAbility -b com.inchway.assist
   ```

4. 应用里：设置 → 用求助用户账号（如 `assisted1`）登录，密码是 `deploy/.env` 里的 `DEMO_PASSWORD`（用 `backend-testdb` 时是测试夹具里的密码）。
5. 首页 → 开始出行。模拟器上默认用轨迹回放：`resources/rawfile/replay/demo-track.json`，北京市中心向东步行约 340 米（公开示例点，与试点无关）。前方 30 米（轮椅 50 米）内有事件时播报，10 米内再播一次；振动用波形条表示。

### 用命令行点按和截屏（自动化验证）

```bash
export MSYS_NO_PATHCONV=1      # Git Bash 不要把 /data/... 改写成 Windows 路径
"$HDC" shell uitest uiInput click 660 1823                 # 坐标是设备像素（Pura 90 为 1320×2856）
"$HDC" shell uitest uiInput inputText 660 1140 assisted1   # 往指定位置的输入框输入
"$HDC" shell snapshot_display -f /data/local/tmp/s.jpeg && "$HDC" file recv /data/local/tmp/s.jpeg s.jpeg
```

- 往密码框输入前先点眼睛图标切成明文，否则安全键盘下输入的字符会不对。
- 键盘弹出时按键可能点到键盘上；编辑密码时截屏是黑的（系统隐私保护）。先点键盘上的“完成”收起键盘再操作。

## 现状（W5 第一步）

- 已完成并在模拟器上验证（11-29）：首页、出行模式（预警引擎、轨迹回放、语音、振动波形）、设置与登录、呼叫志愿者的防误触倒计时。
- 已完成并联调（11-30）：呼叫志愿者接通后端：选求助类型 → 倒计时 → 发起；推送（WebSocket）转语音和振动，志愿者靠近到 200 / 100 / 50 / 20 米各播一次；每 5 秒共享位置；取消、结束；重新打开时恢复进行中的求助。桌面卡片点“呼叫志愿者”直接进入倒计时（可以用 `aa start -a EntryAbility -b com.inchway.assist --ps params '{"action":"callVolunteer"}'` 模拟）。
- 已完成并在模拟器上验证（11-30）：锁屏提示 `presenter/AlertPresenter.ets`（实况窗 → 常驻通知 → 仅应用内，按能力选择；实况窗发不出去时自动降级，未签名的调试包没有 AGC 实况窗权限，模拟器上实际用的是常驻通知），出行中通知随最新提醒更新（最多每 5 秒一次）；出行时申请 location 类型长时任务（`sensors/BackgroundTask.ets`）；首页“重复播报”再播一遍最近一次的提醒。
- 待做：实况窗真机验证（要签名和 AGC 权限）、试点轨迹回放、一键拨号（要先存手机号）、盲道偏离（W6）。
