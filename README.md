# 闪念 · Passport Thoughts

闪念把 FoloToy AI Passport 变成随身语音记录器。按住设备的 OK 键说出想法，安卓手机负责语音识别和整理。Passport 显示一页摘要，手机保留完整版。

## 下载与升级

当前版本为 **v0.8.26**。未连接手机时也可完成、撤销完成或删除待办，操作会持久保存在 Passport，重连后按原始 UUID 精确同步并去重；冲突不会误改其他事项。原生闪念显示区域向上扩展 24 像素、向下扩展 8 像素。无论手机是否连接，Passport 都使用同一套端侧原生排版：手机只发送闪念文本、换行和待办符号，不再参与屏幕渲染或发送页面图片。内置中文双字库为常用字提供抗锯齿显示，并保留完整旧版汉字回退；完成事项显示灰色删除线，待办标题固定且翻页只滚动下方事项，选择模式按待办项移动。普通闪念采用更舒展的 1.2 倍行距，待办采用 1.2 倍事项间距、分隔线与续行分页，长内容不再省略。电池供电下复位启动保持黑屏，浅睡眠或深睡眠的 GPIO 按键唤醒会恢复屏幕，唤醒按键只负责亮屏；闪念整理加强模糊指代拦截、同义事项去重和完成状态保留。新版备份只保存纯文本，旧版图片备份仍可读取。另有分级背光与休眠策略、动态蓝牙参数、同步失败退避和低功耗手机扫描。

- [闪念 Android APK](https://github.com/fanzipei/passport-thoughts/releases/latest/download/Passport-Thoughts.apk)
- [Passport 应用固件（保留数据升级）](https://github.com/fanzipei/passport-thoughts/releases/latest/download/Passport-Thoughts-app.bin)
- [Passport 完整固件（首次安装）](https://github.com/fanzipei/passport-thoughts/releases/latest/download/Passport-Thoughts-full.bin)
- [版本记录和配套分区表](https://github.com/fanzipei/passport-thoughts/releases/latest)

### 保留 Passport 数据

这条命令适用于已运行闪念且使用相同[闪念分区表](partitions.thoughts.csv)的设备。下载 **应用固件**，用数据线连接 Passport，再把 `COM10` 换成实际串口。系统需安装 esptool。

```bash
python -m esptool --chip esp32c3 --port COM10 write_flash 0x10000 Passport-Thoughts-app.bin
```

这条命令只写应用分区，可保留蓝牙配对、已同步的闪念摘要和待上传录音。若无法确认设备分区布局，请先参阅[分区与数据保留指南](docs/development/engineering/firmware-layout.zh_CN.md)核对。完整固件从 `0x0` 写入，适合首次安装或确认可以清除现有数据的场景。

手机 APK 使用同一签名覆盖安装，可保留闪念记录和模型配置。升级后打开 App 并连接 Passport，让新版分页备份同步完成。较长清单会占用多个设备浏览页，上下键可以继续翻看，完成、撤销和删除操作对应原来的事项。

## 使用方式

1. 打开安卓「闪念」，点右上角的 **Passport → 扫描 Passport**。第一次配对时，输入设备上显示的六位数字。
2. 在 Passport 亮屏时长按 OK 约一秒，松手结束录音。也可以在手机上打字或点麦克风。暂时离线的 Passport 录音会在蓝牙重连后上传，已同步的摘要可离线查看。
3. 用 Passport 上下键翻看闪念，短按 OK 打开操作菜单。长按下翻键可进入当前待办清单的选择模式。长按上翻键熄屏，黑屏后的第一次功能键按下只负责唤醒。
4. 想从手机桌面碰一碰打开 App，在 **Passport → 恢复 NFC 唤起**中写入一次标签。写入会替换这枚标签现有的 NDEF 内容。手机开启 NFC 并解锁后，碰一下 Passport 即可打开闪念并尝试重连。Passport 若在深睡，先按一次功能键。

同一件事的多次记录可以合并。手机端支持展开、置顶、编辑和删除，也可以通过界面或语音完成、撤销或删除待办。明确时间的提醒可以同步到 Passport，设备亮屏或黑屏但未深睡时到点响铃，按任意功能键停止。深睡后只由功能键唤醒，不因提醒定时启动；深睡期间到期的提醒会在下次按键唤醒后补响。设备默认使用 55% 背光，在 20 秒无操作后熄屏，电池供电时继续空闲 60 秒可进入深睡。检测到电脑 USB 数据连接时，熄屏后仍保持连接。未连接时先快速广播、后慢速广播；蓝牙传输保持快速连接参数，空闲后降低射频活动。手机后台重连和备份失败采用有上限的指数退避。

## 项目结构

| 目录 | 用途 |
| --- | --- |
| [main/](main/) | ESP32‑C3 固件，负责按键、录音、BLE 同步、离线备份和提醒 |
| [components/bsp/](components/bsp/) | Passport 板级驱动 |
| [tools/android_companion/](tools/android_companion/) | 安卓 App、模型配置工具与测试 |
| [tools/voice_companion/](tools/voice_companion/) | 可选的 PC 端与研究工具 |
| [tests/](tests/) | 固件主机测试 |

## 构建固件

使用 ESP-IDF **5.5.3**，目标为 **ESP32-C3（8 MB Flash）**。工具链安装见 [环境指南](docs/development/engineering/environment-setup.zh_CN.md)。

```bash
idf.py -B build/firmware-local build
./tools/validate.sh
```

已使用相同 [闪念分区表](partitions.thoughts.csv) 的设备，可以只更新应用分区。把下例中的 `COM10` 换成实际端口。

```bash
idf.py -B build/firmware-local -p COM10 app-flash
```

首次安装或从其他固件迁移前，请先检查 [分区和数据保留说明](docs/development/engineering/firmware-layout.zh_CN.md)。旧分区布局可能与闪念不同，刷完整镜像也可能覆盖设备数据。

## 构建安卓 App

需要 Windows PowerShell、JDK 17、Python 3、Android SDK Platform 35、Build Tools 35 和 ADB。手机需运行 Android 8.0 或更新版本，并支持 BLE。NFC 用于碰一碰功能。

```powershell
$sdk = 'C:/Android/Sdk'
$jdk = 'C:/Java/jdk-17'
$android = @{
    BuildTools = "$sdk/build-tools/35.0.0"
    AndroidJar = "$sdk/platforms/android-35/android.jar"
    JavaHome = $jdk
}
./tools/android_companion/build.ps1 @android
./tools/android_companion/build.ps1 @android -LocalProvisioning
```

正式 APK 生成在 `build/android-companion/Passport-Thoughts.apk`。用同一签名覆盖安装可保留手机上的闪念。配置模型时需要上面生成的两个 APK，配置脚本会先安装配置版，写入设置后装回正式版。

## 配置模型

App 在手机上管理闪念和待办。转写调用 MyLLM 的 `firered2-aed-int8`，日常整理调用 `qwen3.8-27b`。需要补资料时，使用本地 `.env` 指定的研究模型。对接 OpenAI 兼容服务时，`API_BASE_URL` 必须是 HTTPS；`BRAVE_SEARCH_API_KEY` 可选。

在仓库根目录创建本地 `.env`，将示例值换成自己的配置。

```dotenv
API_SOURCE=OPENAI-COMPATIBLE
API_BASE_URL=https://example.com/v1
API_MODEL=your-research-model
API_KEY=replace-me
```

在当前终端设置 `MYLLM_API_KEY`，然后连接手机并授权 USB 调试。使用下面的命令写入配置。

```powershell
python -m pip install python-dotenv
& "$sdk/platform-tools/adb.exe" devices
$device = 'your-adb-device-serial'
python tools/android_companion/provision_model.py $device --adb "$sdk/platform-tools/adb.exe"
```

配置会写入 App 私有存储。语音识别和模型整理会按任务向相应服务发请求。请勿提交 `.env`、密钥、设备日志、签名文件或本地构建产物。

## 致谢与许可

项目基于 [FoloToy AI Passport](https://github.com/FoloToy/ai-passport)，沿用 [MIT 许可](LICENSE)。菜单字体的许可见 [SIL Open Font License](assets/fonts/passport-menu-OFL.txt)。
