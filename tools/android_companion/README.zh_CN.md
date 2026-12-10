[English](README.md) · **简体中文**

# Passport 闪念安卓 App

屏幕亮起时，按住 OK 一秒开始录音，松开结束，单次最长 30 秒。安卓 App 通过 MyLLM 转写和整理，查找公开资料时使用 `.env` 配置的研究模型。新录音可以合并进匹配的旧闪念。手机只发送文本、换行和待办符号，连接与离线页面都由 Passport 原生排版。

Passport 的上下键切换单页摘要。短按 OK 打开操作菜单，可以置顶或取消置顶。删除须再次确认。手机上可以查看相对完整的正文和资料链接。

Passport 在 20 秒无操作后关屏，电池供电时再空闲 60 秒可进入深睡。电脑 USB 已连接时，熄屏后仍保持连接。黑屏后的第一次功能键按下只亮屏，松开后再按即可操作。

用 `tools/android_companion/build.ps1` 和 `tools/android_companion/build.ps1 -LocalProvisioning` 构建。在调用环境设置 `MYLLM_API_KEY` 后运行 `python tools/android_companion/provision_model.py <adb-device>`，配置 MyLLM 和 `.env` 里的研究模型。密钥保存在 App 私有存储，并安装正式包 `build/android-companion/Passport-Thoughts.apk`。

请搭配闪念固件使用。初次配对时按手机提示输入 Passport 显示的数字。可在 App 的「Passport → 恢复 NFC 唤起」中写入启动记录，蓝牙断开时也能写入。写入会替换所触碰标签现有的 NDEF 内容。写入后，用已解锁的手机碰一下 Passport 即可打开 App。Passport 若在深睡，先按一下功能键再连接。

配对后，App 打开时会重连已记住的 Passport，并按浏览顺序备份最多 250 条简短版和相应提醒时间。断开手机后可用上下键翻看上一次完整备份，断电再开机后也能查看。设备还能保存 8 条最长 30 秒的录音，等待下次连接。

手机通过蓝牙校准 Passport 的时钟和时区，屏幕显示本地日期和分钟。新闪念明确要求提醒且日期、时间可判断时，每条最多设置三个闹钟。只说下午、未说几点时使用 15:00。提醒旋律最多循环 30 秒，按任一功能键即可停止。设备断电重启后，需要重连以校准时间，再使用闹钟。

`partitions.thoughts.csv` 在 `0x4fa000` 到 `0x600000` 新增 `thought_text` 分区，并保留已有出厂数据分区和录音队列。原地升级时先确认设备的新增区域未使用，再分别将已校验的分区表和应用写入 `0x8000`、`0x10000`。
