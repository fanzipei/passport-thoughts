[English](README.md) · **简体中文**

# AI Passport 语音问答

固件开机直接进入问答界面。Windows 通过蓝牙与 Passport 配对，在本机识别设备麦克风的录音，再用项目 .env 中的配置把转写文字交给 Kimi Code。请保持配套程序开启，并让设备处于蓝牙范围内。对话保存在配套程序的内存中，退出程序后清除。回答由 Windows 排版后传回设备，以黑白分页显示。

在 Windows 下，从项目根目录使用 Python 3.12 安装配套程序：

```powershell
py -3.12 -m venv build/voice-companion-env
build/voice-companion-env/Scripts/python.exe -m pip install -r tools/voice_companion/requirements.txt
```

打开[启动设置程序](start-settings.cmd)。附近有多台设备时，先点**扫描**选择设备，再点**连接设备**。首次配对时，在配套程序的配对对话框中输入设备屏幕上的六位 PIN。首次使用某个语音模型会下载模型文件。也可以在同一个窗口测试 Kimi 连接。

- 长按 **OK**，出现 Recording 后开始说话，最长 12 秒。松开即提交。再次长按 **OK** 可以语音追问。
- 短按**上键**或**下键**翻页。读到末页后默认选中第一条追问。短按**下键**查看全部建议，再用上下键切换，或直接按 **OK** 发送当前选中的问题。
- 长按**上键**删除当前对话，如有上一段对话则返回。长按**下键**开启新对话。
- 小屏支持段落、标题、加粗、列表、简单表格和能够访问的 HTTPS Markdown 图片。宽表格转为带字段名的条目。图片加载失败时显示替代文字。

每次开始连接时，程序会重新读取 .env。修改模型配置后，可点击**测试模型**检查连接。

## 独立 Wi-Fi 模式

先用蓝牙配对，再在设置窗口填入 2.4 GHz Wi-Fi 的网络名称和密码。点击**保存并连接**，设置通过已认证的蓝牙连接发送。可先留空问答服务字段以验证 Wi-Fi，也可同时填入 WSS 地址和独立的服务令牌。设备获取 IP 后保存设置，随后开机可以自动重连。**忘记网络**会移除此应用保存的网络配置。

独立语音问答需要一个能够从互联网访问、具备可信 TLS 证书的网关。网关可以运行在 Linux 主机上，无需 Windows 配套程序一直开启。网关负责语音识别、调用 Kimi 和排版，并且一次允许一台 Passport 连接，对话保存在运行进程的内存中。

1. 在主机上准备私有环境文件，填入 Kimi 配置和 `PASSPORT_GATEWAY_TOKEN`。可用 `python -c "import secrets; print(secrets.token_urlsafe(32))"` 生成令牌。服务令牌与 Kimi 密钥分别保存。
2. 从项目根目录运行 `docker build -t passport-voice tools/voice_companion`，然后运行 `docker run --rm -p 127.0.0.1:8765:8765 --mount type=bind,src=/absolute/path/passport.env,dst=/run/secrets/passport.env,readonly passport-voice`。请确保容器用户可读取挂载的环境文件。网关首次运行会下载语音模型。
3. 为服务器域名配置 HTTPS 反向代理，并开启 WebSocket 升级。例如在 Caddy 的站点配置中加入 `reverse_proxy 127.0.0.1:8765`。在 Windows 设置程序中填入 `wss://YOUR_HOST/voice` 和上面生成的服务令牌。
4. 等待 Windows 设置窗口提示设备已连接问答服务，随后停止 Windows 连接，在设备上试问一句。

也可以直接运行 `python tools/voice_companion/gateway.py`，保留默认的本地监听，通过 HTTPS 反向代理对外提供服务。Linux 需要安装 Noto Sans CJK 字体和 requirements.txt 中的依赖。
