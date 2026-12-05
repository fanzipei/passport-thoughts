[简体中文](README.zh_CN.md) · **English**

# Passport Voice companion

The firmware opens directly to Pocket Q&A. Windows pairs with the Passport over Bluetooth, transcribes the Passport microphone locally, and forwards the transcript to Kimi Code using the project’s .env settings. Keep the companion open and within Bluetooth range. Conversations stay in memory until the companion exits. The firmware displays answers as monochrome pages rendered by Windows.

From the project root on Windows, set up the companion with Python 3.12:

```powershell
py -3.12 -m venv build/voice-companion-env
build/voice-companion-env/Scripts/python.exe -m pip install -r tools/voice_companion/requirements.txt
```

Open [Start settings](start-settings.cmd). Select **Scan** if more than one device is nearby, then select **Connect**. On first pairing, enter the six-digit PIN shown on the Passport in the companion’s pairing dialog. The first launch of a speech model downloads its files. You can test the Kimi connection in the same window.

- Hold **OK** until Recording appears, speak for up to 12 seconds, then release. Hold **OK** again to ask a voice follow-up.
- Tap **Up** or **Down** to page through the answer. At the end, the first suggestion is selected by default. Tap **Down** to see all suggestions, use the arrow keys to change the selection, or press **OK** to send the selection.
- Hold **Up** to delete the current conversation and return to the previous one if present. Hold **Down** to start a fresh conversation.
- The small screen supports paragraphs, headings, bold, lists, compact tables, and reachable HTTPS Markdown images. Wide tables become labeled records. Images that cannot be retrieved are replaced with their alternative text.

The model settings are read from .env when you start a connection. Use the **Test model** button after changing them.

## Standalone Wi-Fi mode

Pair over Bluetooth, then enter the 2.4 GHz network name and password in the settings window. **Save and connect** sends them over the authenticated Bluetooth link. Leave gateway settings blank to check Wi-Fi only, or enter the WSS URL and a separate gateway token. The device saves the settings after obtaining an IP address and reconnects on boot. **Forget network** removes this application's saved configuration.

Standalone voice needs a running Internet-accessible gateway and a trusted TLS certificate. The gateway can run on a Linux host without the Windows companion. It transcribes the audio, calls Kimi and renders pages. It accepts one connected Passport and holds its conversation history in process memory.

1. On the host, create a private environment file with the Kimi configuration and `PASSPORT_GATEWAY_TOKEN`. Generate a separate token with `python -c "import secrets; print(secrets.token_urlsafe(32))"`. Keep this token distinct from the Kimi key.
2. From the project root, build with `docker build -t passport-voice tools/voice_companion`. Run it with `docker run --rm -p 127.0.0.1:8765:8765 --mount type=bind,src=/absolute/path/passport.env,dst=/run/secrets/passport.env,readonly passport-voice`. Ensure the container user can read the mounted environment file. The speech model downloads at first launch.
3. Configure an HTTPS reverse proxy for the host name with WebSocket upgrades enabled. For example, a Caddy site block may use `reverse_proxy 127.0.0.1:8765`. In Windows, set the gateway to `wss://YOUR_HOST/voice` and enter the generated gateway token.
4. Wait for the Windows settings window to report that the device has connected to the question-answering service. Then stop the Windows connection and test a voice question on the device.

The service can also run from Python with `python tools/voice_companion/gateway.py`. Keep the default loopback binding behind the HTTPS proxy. Linux needs Noto Sans CJK fonts and the packages in requirements.txt.
