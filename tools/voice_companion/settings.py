"""Small Windows settings window for the Passport Voice companion."""
import asyncio
from queue import Empty, SimpleQueue
import sys
import threading
import tkinter as tk
from tkinter import simpledialog, ttk

from bleak import BleakScanner
from companion import Companion, Kimi, ROOT, SERVICE, Speech, discover


def main():
    window = tk.Tk()
    window.title("AI Passport · 语音问答")
    window.geometry("585x455")
    window.minsize(545, 430)
    panel = ttk.Frame(window, padding=20)
    panel.pack(fill="both", expand=True)
    panel.columnconfigure(1, weight=1)
    messages = SimpleQueue()
    address = tk.StringVar()
    speech_model = tk.StringVar(value="base")
    wifi_fields = [tk.StringVar() for _ in range(4)]
    status = tk.StringVar(value="开启设备后扫描，或直接连接附近的 Passport Voice。")
    stop = threading.Event()
    worker = None
    live_companion = None
    link_loop = None

    def report(value):
        messages.put(("status", value))
        if "--connect" in sys.argv:
            print(value, flush=True)

    async def pairing_pin():
        loop = asyncio.get_running_loop()
        pending = loop.create_future()
        messages.put(("pin", (loop, pending)))
        return await pending

    def run_job(coroutine):
        nonlocal worker
        if worker and worker.is_alive():
            return

        def background():
            try:
                asyncio.run(coroutine())
            except Exception as error:
                report(str(error) if isinstance(error, (ValueError, RuntimeError))
                       and str(error).startswith(("API_", "Kimi ")) else f"操作失败：{type(error).__name__}")
            finally:
                messages.put(("done", None))

        stop.clear()
        connect_button.state(["disabled"])
        scan_button.state(["disabled"])
        test_button.state(["disabled"])
        worker = threading.Thread(target=background, daemon=True)
        worker.start()

    def scan():
        async def work():
            report("正在扫描蓝牙设备…")
            devices = await BleakScanner.discover(timeout=5, return_adv=True)
            options = [f"{d.address}  {adv.local_name or d.name or 'Passport Voice'}"
                       for d, adv in devices.values() if SERVICE in adv.service_uuids]
            messages.put(("devices", options))
            report(f"找到 {len(options)} 台 Passport Voice。" if options else "未找到设备。请确认设备已开机。")
        run_job(work)

    def connect():
        chosen = address.get().strip().split()
        target = chosen[0] if chosen else None
        speech_name = speech_model.get()

        async def work():
            nonlocal live_companion, link_loop
            link_loop = asyncio.get_running_loop()
            kimi = Kimi(ROOT / ".env")
            if live_companion is None:
                live_companion = Companion(kimi, Speech(speech_name), report)
            else:
                live_companion.kimi = kimi
                if live_companion.speech.name != speech_name:
                    live_companion.speech = Speech(speech_name)
            report("正在准备本地语音识别…")
            await asyncio.to_thread(live_companion.speech.load)
            while not stop.is_set():
                report("正在寻找设备…")
                try:
                    device = await discover(target)
                    if device and not stop.is_set():
                        report("正在配对。如 Windows 要求 PIN，请输入设备屏幕上的数字。")
                        await live_companion.run_link(device, stop.is_set, pairing_pin)
                except Exception as error:
                    if str(error).startswith("Windows pairing:"):
                        report(f"配对没有完成（{error}）。可重新点击连接设备。")
                        return
                    report(f"连接断开：{type(error).__name__}，正在重试。")
                if not stop.is_set():
                    await asyncio.sleep(2)
            report("已停止连接。")
        run_job(work)

    def configure_wifi(operation):
        if not link_loop or not link_loop.is_running() or not live_companion or not live_companion.client:
            status.set("请先通过蓝牙连接 Passport，再设置设备的 Wi-Fi。")
            return
        fields = tuple(item.get() for item in wifi_fields) if operation == 'J' else None

        async def send_settings():
            try:
                await live_companion.wifi_action(operation, fields)
                if fields is not None:
                    messages.put(("clear_fields", None))
            except ValueError as error:
                report(str(error))
            except Exception as error:
                report(f"发送 Wi-Fi 设置失败：{type(error).__name__}")

        asyncio.run_coroutine_threadsafe(send_settings(), link_loop)

    def test():
        async def work():
            report("正在测试 Kimi Code…")
            kimi = Kimi(ROOT / ".env")
            await asyncio.to_thread(kimi.ask, "请用一句话解释无线通信。")
            report(f"Kimi Code 测试成功（{kimi.model}）。")
        run_job(work)

    def pump():
        try:
            while True:
                kind, value = messages.get_nowait()
                if kind == "status":
                    status.set(value)
                elif kind == "devices":
                    devices["values"] = value
                    if len(value) == 1:
                        devices.current(0)
                elif kind == "pin":
                    loop, pending = value
                    pin = simpledialog.askstring("蓝牙配对", "输入 AI Passport 屏幕上的六位 PIN。", parent=window)
                    loop.call_soon_threadsafe(pending.set_result, pin)
                elif kind == "done":
                    for button in (connect_button, scan_button, test_button):
                        button.state(["!disabled"])
                elif kind == "clear_fields":
                    wifi_fields[1].set("")
                    wifi_fields[3].set("")
        except Empty:
            pass
        window.after(100, pump)

    ttk.Label(panel, text="AI Passport", font=("Microsoft YaHei UI", 17, "bold")).grid(
        row=0, column=0, columnspan=3, sticky="w", pady=(0, 14))
    ttk.Label(panel, text="蓝牙设备").grid(row=1, column=0, sticky="w", padx=(0, 12))
    devices = ttk.Combobox(panel, textvariable=address, state="readonly")
    devices.grid(row=1, column=1, sticky="ew")
    scan_button = ttk.Button(panel, text="扫描", command=scan)
    scan_button.grid(row=1, column=2, padx=(8, 0))
    ttk.Label(panel, text="语音识别").grid(row=2, column=0, sticky="w", pady=10)
    ttk.Combobox(panel, textvariable=speech_model, values=("base", "small"), state="readonly").grid(
        row=2, column=1, sticky="ew")
    controls = ttk.Frame(panel)
    controls.grid(row=3, column=0, columnspan=3, sticky="w", pady=(4, 12))
    connect_button = ttk.Button(controls, text="连接设备", command=connect)
    connect_button.pack(side="left")
    ttk.Button(controls, text="停止连接", command=stop.set).pack(side="left", padx=8)
    test_button = ttk.Button(controls, text="测试模型", command=test)
    test_button.pack(side="left")
    wifi = ttk.LabelFrame(panel, text="Passport 直连 Wi-Fi（2.4 GHz）", padding=10)
    wifi.grid(row=4, column=0, columnspan=3, sticky="ew", pady=(0, 12))
    wifi.columnconfigure(1, weight=1)
    for row, label in enumerate(("网络名称（SSID）", "Wi-Fi 密码", "问答服务（wss://）", "问答服务令牌")):
        ttk.Label(wifi, text=label).grid(row=row, column=0, sticky="w", padx=(0, 10), pady=2)
        ttk.Entry(wifi, textvariable=wifi_fields[row], show="•" if row in (1, 3) else "").grid(
            row=row, column=1, sticky="ew", pady=2)
    wifi_actions = ttk.Frame(wifi)
    wifi_actions.grid(row=4, column=0, columnspan=2, sticky="w", pady=(6, 0))
    ttk.Button(wifi_actions, text="保存并连接", command=lambda: configure_wifi('J')).pack(side="left")
    ttk.Button(wifi_actions, text="刷新状态", command=lambda: configure_wifi('V')).pack(side="left", padx=8)
    ttk.Button(wifi_actions, text="忘记网络", command=lambda: configure_wifi('U')).pack(side="left")
    ttk.Label(panel, textvariable=status, wraplength=510).grid(row=5, column=0, columnspan=3, sticky="w")
    window.protocol("WM_DELETE_WINDOW", lambda: (stop.set(), window.destroy()))
    pump()
    if len(sys.argv) == 3 and sys.argv[1] == "--connect":
        address.set(sys.argv[2])
        window.after(350, connect)
    window.mainloop()


if __name__ == "__main__":
    main()
