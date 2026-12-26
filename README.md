# 眠钟 · SleepChime

从入睡时刻开始计时的 Android 闹钟。晚上睡 7 小时，白天小睡 1 小时，两个时长都能调整。可用勿扰状态触发，或在床边点一下「我睡了」。

**Android 8.0+** · [下载 0.2.5 预览版](https://github.com/Halo0sama/SleepChime/releases/tag/v0.2.5) · [MIT](LICENSE)

<p align="center">
  <img src="docs/screenshots/emulator/home_idle-light.png" width="235" alt="眠钟待命界面，夜间目标为七小时">
  <img src="docs/screenshots/emulator/ring-dark.png" width="235" alt="深色响铃页，提供稍后提醒和起床按钮">
</p>

上图为模拟器预览。实际外观和权限选项随系统版本不同。

## 先试一次手动计时

1. 安装 `SleepChime-0.2.5.apk`，允许通知和精确闹钟。若系统限制后台运行或全屏提醒，按引导检查对应权限。
2. 在设置里选择夜间窗口、目标睡眠时长和生效星期。点「我睡了」后核对预计响铃时间。
3. 想自动触发时，再允许读取勿扰状态。如果手环能在检测到入睡后同步开启手机勿扰，眠钟就可以据此计时。普通勿扰也可能触发，请根据自己的使用习惯选择。
4. 可选授权 Health Connect 读取睡眠记录。记录同步后，应用可以据此校准预计响铃时间。手环数据可能延迟，设备和系统的支持情况也会影响效果。

| 功能 | 何时使用 |
| --- | --- |
| 早醒取消 | 勿扰结束或睡眠记录结束后，经过宽限期取消不再需要的闹钟 |
| 课表与提醒 | 导入 WakeUp 等工具导出的 ICS 课表，按次日早课推算睡前提醒 |
| AI 睡眠管家 | 可配置自己的 DeepSeek API Key，或选择云雀联动。支持询问睡眠计划、修改设置和操作闹钟 |
| Shizuku | 可选的授权辅助，使用前请核对系统权限提示 |

## 隐私与限制

发行包不含开发者密钥。基本计时无需配置 AI。启用外部服务后，相关对话、睡眠记录、课程或设置可能作为上下文传给所选服务。请按需开启，反馈问题时不要提交健康记录、课表、登录信息或 API Key。仓库中的 ICS 为合成测试样例。

预览版采用独立发行签名，旧调试版不能直接覆盖安装。迁移前先记录需要保留的设置。请在自己的手机上测试锁屏、后台与实际响铃，重要日程建议同时保留系统闹钟。

## 本地开发

使用 JDK 21、Android SDK 37、Build Tools 36.0.0 和 37.0.0。仓库包含 Gradle Wrapper。

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

调试 APK 位于 `app/build/outputs/apk/debug/`。发布构建使用 `:app:assembleRelease`，输出未签名 APK，发布前须自行签名。公开版在应用内配置密钥，不读取本地 apikey.properties。

停用时先取消待响闹钟和自动触发，再按需撤销勿扰、健康数据和后台权限。
