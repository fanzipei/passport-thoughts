"""Windows BLE bridge, local speech recognition and Kimi Code question answering."""
from __future__ import annotations

import argparse
import asyncio
from dataclasses import dataclass, field
import json
import ipaddress
from pathlib import Path
import struct
import sys
import threading
from urllib.parse import urlsplit
import urllib.error
import urllib.request

from bleak import BleakClient, BleakScanner
from dotenv import dotenv_values
import numpy as np

from render import PAGE_BYTES, render, suggestions_page
from page_wire import pack_page

ROOT = Path(__file__).resolve().parents[2]
SERVICE = "aa820001-95fe-41db-a8f3-2e96797cf539"
RX = "aa820002-95fe-41db-a8f3-2e96797cf539"
TX = "aa820003-95fe-41db-a8f3-2e96797cf539"
ENDPOINT = "https://api.kimi.com/coding/v1/chat/completions"
HEADER = struct.Struct("<BH")
SEQ = struct.Struct("<H")
WORD_LIMIT = 96_000
SYSTEM = (
    "你是随身问答助手。按用户语言回答。屏幕很小，请简洁并使用短段落。"
    "可以用 Markdown 标题、列表、加粗和至多三列的表格。"
    "加粗使用成对且不转义的双星号，星号紧贴内容，两侧留空格。"
    "仅在上下文有确切图片链接时使用 Markdown 图片，不虚构链接。"
    '只返回一个 JSON 对象，字段 answer 为 Markdown 字符串，字段 followups 为三个互不重复、'
    '各不超过 26 个汉字的追问字符串数组。不要给整个 JSON 加代码围栏。'
)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


async def pair_windows(address, get_pin):
    from winrt.windows.devices.bluetooth import BluetoothLEDevice
    from winrt.windows.devices.enumeration import (
        DeviceInformation, DevicePairingKinds, DevicePairingProtectionLevel, DevicePairingResultStatus,
    )

    remote = await BluetoothLEDevice.from_bluetooth_address_async(int(address.replace(":", ""), 16))
    if remote is None:
        raise RuntimeError("Windows could not locate the selected BLE device")
    try:
        info = await DeviceInformation.create_from_id_async(remote.device_id)
        if not info.pairing.is_paired:
            loop = asyncio.get_running_loop()
            custom = info.pairing.custom

            async def enter_pin(args, deferral):
                try:
                    pin = await get_pin()
                    if pin and len(pin) == 6 and pin.isascii() and pin.isdecimal():
                        args.accept_with_pin(pin)
                finally:
                    deferral.complete()

            def requested(_, args):
                if args.pairing_kind == DevicePairingKinds.PROVIDE_PIN:
                    deferral = args.get_deferral()
                    loop.call_soon_threadsafe(lambda: asyncio.create_task(enter_pin(args, deferral)))

            token = custom.add_pairing_requested(requested)
            try:
                result = await custom.pair_with_protection_level_async(
                    DevicePairingKinds.PROVIDE_PIN, DevicePairingProtectionLevel.ENCRYPTION_AND_AUTHENTICATION
                )
            finally:
                custom.remove_pairing_requested(token)
            if result.status not in {DevicePairingResultStatus.PAIRED, DevicePairingResultStatus.ALREADY_PAIRED}:
                raise RuntimeError(f"Windows pairing: {result.status.name}")
    finally:
        remote.close()


class Kimi:
    def __init__(self, env_path):
        config = dotenv_values(env_path, interpolate=False)
        if (config.get("API_SOURCE") or "").upper() != "KIMI-CODE":
            raise ValueError("API_SOURCE must be KIMI-CODE")
        self.key = config.get("API_KEY")
        if not self.key:
            raise ValueError("API_KEY is missing")
        name = (config.get("API_MODEL") or "").strip()
        self.model = {"K3.1 Pro": "k3.1-pro"}.get(name, name)
        if not self.model:
            raise ValueError("API_MODEL is missing")
        self.endpoint = ENDPOINT
        self.kimi_protocol = True

    def ask(self, question, history=()):
        messages = [{"role": "system", "content": SYSTEM}]
        for q, a in history[-8:]:
            messages.extend(({"role": "user", "content": q}, {"role": "assistant", "content": a}))
        messages.append({"role": "user", "content": question})
        answer = self.complete_json(messages, max_tokens=2304)
        if not isinstance(answer.get("answer"), str) or not answer["answer"].strip():
            raise ValueError("Kimi returned an empty answer")
        followups = answer.get("followups")
        if (not isinstance(followups, list) or len(followups) != 3
                or any(not isinstance(q, str) or not q.strip() for q in followups)):
            raise ValueError("Kimi did not return three suggested questions")
        return answer["answer"], [q.strip().replace("\n", " ")[:32] for q in followups]

    def complete_json(self, messages, max_tokens=2304):
        payload = dict(model=self.model, messages=messages,
                       max_tokens=max_tokens, response_format={"type": "json_object"})
        if self.kimi_protocol:
            payload["reasoning_effort"] = "low"
        request = urllib.request.Request(
            self.endpoint, data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
            headers={"Content-Type": "application/json", "Authorization": "Bearer " + self.key,
                     "User-Agent": "Passport-Voice-Companion/1.0"},
        )
        try:
            with urllib.request.build_opener(NoRedirect).open(request, timeout=55) as response:
                result = json.load(response)
        except urllib.error.HTTPError as error:
            service = "Kimi" if self.kimi_protocol else "Model provider"
            raise RuntimeError(f"{service} returned HTTP {error.code}") from None
        if self.kimi_protocol and result.get("model") != self.model:
            raise RuntimeError(f"Kimi did not return the configured model ({self.model})")
        choice = result["choices"][0]
        if choice.get("finish_reason") != "stop":
            raise RuntimeError("Model answer was incomplete")
        answer = json.loads(choice["message"]["content"])
        if not isinstance(answer, dict):
            raise ValueError("Model returned a non-object JSON response")
        return answer


class StudyModel(Kimi):
    """Load the configured JSON-capable provider independently of card rules."""

    def __init__(self, env_path):
        cfg = dotenv_values(env_path, interpolate=False)
        if (cfg.get("API_SOURCE") or "").upper() == "KIMI-CODE":
            super().__init__(env_path)
            return
        if (cfg.get("API_SOURCE") or "").upper() != "OPENAI-COMPATIBLE":
            raise ValueError("API_SOURCE must be KIMI-CODE or OPENAI-COMPATIBLE")
        base = (cfg.get("API_BASE_URL") or "").rstrip("/")
        parsed = urlsplit(base)
        if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment:
            raise ValueError("API_BASE_URL must be an HTTPS service base URL")
        self.key = cfg.get("API_KEY")
        self.model = cfg.get("API_MODEL")
        if not self.key or not self.model:
            raise ValueError("API_KEY and API_MODEL are required")
        self.endpoint = base + "/chat/completions"
        self.kimi_protocol = False


def decode_audio(data):
    values = np.bitwise_not(np.frombuffer(data, dtype=np.uint8)).astype(np.int32)
    amplitude = (((values & 15) << 3) + 132) << ((values >> 4) & 7)
    pcm = np.where(values & 128, 132 - amplitude, amplitude - 132).astype(np.float32) / 32768
    # Interpolate 8 kHz voice samples to the 16 kHz required by Whisper.
    if pcm.size == 0:
        return pcm
    return np.interp(np.arange(pcm.size * 2) / 2, np.arange(pcm.size), pcm).astype(np.float32)


class Speech:
    def __init__(self, model):
        self.name = model
        self.model = None
        self.lock = threading.Lock()

    def load(self):
        with self.lock:
            if self.model is None:
                from faster_whisper import WhisperModel
                self.model = WhisperModel(self.name, device="cpu", compute_type="int8",
                                          download_root=str(ROOT / "build" / "speech-models"))

    def transcribe(self, samples):
        if samples.size < 3200 or np.max(np.abs(samples), initial=0) < 0.005:
            return ""
        self.load()
        with self.lock:
            segments, _ = self.model.transcribe(samples, beam_size=3, vad_filter=True,
                                                condition_on_previous_text=False)
            return "".join(segment.text for segment in segments).strip()


@dataclass
class Recording:
    request_id: int
    next_seq: int = 0
    data: bytearray = field(default_factory=bytearray)
    valid: bool = True

    def add(self, payload):
        if len(payload) < 3 or self.next_seq != SEQ.unpack_from(payload)[0]:
            self.valid = False
        if len(self.data) + len(payload) - 2 > WORD_LIMIT:
            self.valid = False
        if self.valid:
            self.data.extend(payload[2:])
            self.next_seq += 1


@dataclass
class Conversation:
    history: list = field(default_factory=list)
    pages: list = field(default_factory=list)
    suggestions: list = field(default_factory=list)


class Companion:
    def __init__(self, kimi, speech, report=print):
        self.kimi, self.speech, self.report = kimi, speech, report
        self.conversations = [Conversation()]
        self.recording = None
        self.task = None
        self.client = None
        self.wifi_request = 0
        self.wifi_supported = False
        self.wifi_busy = False
        self.fast_pages = False
        self.page_lock = asyncio.Lock()

    async def wifi_action(self, operation, fields=None):
        if self.wifi_busy:
            raise ValueError("正在发送上一项 Wi-Fi 设置，请稍后重试。")
        self.wifi_busy = True
        try:
            await self._send_wifi_action(operation, fields)
        finally:
            self.wifi_busy = False

    async def _send_wifi_action(self, operation, fields):
        client = self.client
        if client is None or not client.is_connected:
            raise ValueError("请先通过蓝牙连接 Passport。")
        if not self.wifi_supported and operation != "V":
            raise ValueError("设备尚未确认支持 Wi-Fi 配置，请先刷新状态。")
        self.wifi_request = (self.wifi_request + 1) & 0xffff
        request_id = self.wifi_request
        if fields is not None:
            ssid, password, gateway, token = fields
            if gateway:
                parts = urlsplit(gateway)
                if parts.scheme != "wss" or not parts.hostname or parts.username or parts.password or parts.query or parts.fragment:
                    raise ValueError("服务地址须为 wss:// 开头的地址，且不包含账号、查询参数或片段。")
                if len(token) < 24 or not token.isascii() or any(not (c.isalnum() or c in '-_') for c in token):
                    raise ValueError("服务令牌至少 24 位，只能使用英文字母、数字、短横线和下划线。")
            if bool(gateway) != bool(token):
                raise ValueError("服务地址和服务令牌须同时填写，或同时留空。")
            values = [text.encode('utf-8') for text in fields]
            if not values[0] or any(len(value) > limit or b'\0' in value
                                    for value, limit in zip(values, (32, 64, 159, 96))):
                raise ValueError("网络名称、密码或服务配置长度不符合要求。")
            chunk = max(23, min(247, client.mtu_size)) - 8
            for i, value in enumerate(values):
                for offset in range(0, max(1, len(value)), chunk):
                    await self.send(client, 'W', request_id, bytes((i, offset)) + value[offset:offset + chunk])
        await self.send(client, operation, request_id)

    @property
    def conversation(self):
        return self.conversations[-1]

    def cancel(self):
        if self.task:
            self.task.cancel()
            self.task = None

    async def send(self, client, operation, request_id, payload=b""):
        packet = HEADER.pack(ord(operation), request_id) + payload
        for attempt in range(5):
            try:
                await client.write_gatt_char(RX, packet, response=True)
                return
            except Exception:
                if not client.is_connected or attempt == 4:
                    raise
                await asyncio.sleep(0.02)

    async def page(self, client, request_id, index=0, follow=False, prefetch=False):
        async with self.page_lock:
            await self._page(client, request_id, index, follow, prefetch)
            if self.fast_pages and not prefetch and not follow:
                total = len(self.conversation.pages)
                if total:
                    await self._page(client, request_id, index + 1, index + 1 >= total, True)

    async def _page(self, client, request_id, index, follow, prefetch):
        conversation = self.conversation
        total = len(conversation.pages)
        if total == 0:
            if not prefetch:
                await self.send(client, "I", request_id)
            return
        if follow:
            index = 0 if self.fast_pages else index % 3
            page = suggestions_page(conversation.suggestions, None if self.fast_pages else index)
        else:
            index = min(index, total - 1)
            page = conversation.pages[index]
        if len(page) != PAGE_BYTES:
            raise ValueError("Unexpected page size")
        flags = int(follow) | (2 if prefetch else 0) | (4 if follow and self.fast_pages else 0)
        await self.send(client, "B", request_id, bytes((index, total, flags)))
        mtu = min(247, max(23, client.mtu_size))
        chunk = mtu - 6
        compressed = pack_page(page) if self.fast_pages else page
        opcode, payload = ("R", compressed) if len(compressed) < len(page) else ("C", page)
        for offset in range(0, len(payload), chunk):
            await self.send(client, opcode, request_id, payload[offset:offset + chunk])
        await self.send(client, "Z", request_id)

    async def answer(self, client, request_id, question=None, audio=None):
        current = self.conversation
        try:
            if question is None:
                self.report("Listening ended. Recognizing speech locally...")
                question = await asyncio.to_thread(self.speech.transcribe, decode_audio(audio))
                if not question:
                    await self.send(client, "!", request_id, b"\x01")
                    self.report("No speech detected.")
                    return
            await self.send(client, "T", request_id)
            self.report("Asking the model...")
            answer, suggestions = await asyncio.to_thread(self.kimi.ask, question, current.history[:])
            pages = await asyncio.to_thread(render, question, answer)
            current.history.append((question, answer))
            current.history[:] = current.history[-16:]
            current.pages = pages
            current.suggestions = suggestions
            await self.page(client, request_id)
            self.report(f"Answer sent ({len(pages)} pages).")
        except Exception as error:
            self.report(str(error) if isinstance(error, RuntimeError) and str(error).startswith("Kimi ")
                        else f"Request failed: {type(error).__name__}")
            if client.is_connected:
                try:
                    await self.send(client, "!", request_id)
                except Exception:
                    pass

    async def handle(self, client, packet):
        if len(packet) < HEADER.size:
            return
        opcode, request_id = HEADER.unpack_from(packet)
        operation, payload = chr(opcode), packet[HEADER.size:]
        if operation == 'w' and request_id == self.wifi_request and len(payload) == 6:
            self.wifi_supported = True
            state, reason = payload[:2]
            ip = ipaddress.IPv4Address(payload[2:])
            labels = ('设备未连接 Wi-Fi，蓝牙问答可用。', '设备正在连接 Wi-Fi…', f'设备已连接 Wi-Fi（{ip}）。',
                      f'设备已连接问答服务（{ip}），可离开电脑使用。', f'设备未能保存或连接 Wi-Fi（代码 {reason}）。')
            if state < len(labels):
                self.report(labels[state])
            return
        if operation == "A":
            if self.recording and request_id == self.recording.request_id:
                self.recording.add(payload)
            return
        if operation in {"E", "X"}:
            recording = self.recording
            if recording is None or request_id != recording.request_id:
                return
            self.recording = None
            if operation == "X":
                return
            if (not recording.valid or len(payload) != 2
                    or SEQ.unpack(payload)[0] != recording.next_seq):
                self.report("Audio packets were lost. Please retry.")
                await self.send(client, "!", request_id)
                return
            self.task = asyncio.create_task(self.answer(client, request_id, audio=bytes(recording.data)))
            return

        if operation == "S":
            self.cancel()
            self.recording = Recording(request_id)
            return
        if operation == "L" and len(payload) == 1 and self.fast_pages:
            await self.page(client, request_id, payload[0], payload[0] == 255, prefetch=True)
            return
        if operation not in {"N", "D", "H", "P", "F", "Q"} or len(payload) != 1:
            return
        self.cancel()
        self.recording = None
        if operation == "H":
            self.fast_pages = bool(payload[0] & 1)
            await self.page(client, request_id)
            return
        if operation == "N":
            self.conversations.append(Conversation())
            self.conversations[:] = self.conversations[-10:]
        elif operation == "D":
            self.conversations.pop()
            if not self.conversations:
                self.conversations.append(Conversation())
        elif operation == "Q" and payload[0] < len(self.conversation.suggestions):
            self.task = asyncio.create_task(
                self.answer(client, request_id, question=self.conversation.suggestions[payload[0]])
            )
            return
        await self.page(client, request_id, payload[0], operation == "F")

    async def run_link(self, device, stopped=lambda: False, get_pin=None):
        queue = asyncio.Queue(maxsize=256)
        disconnected = asyncio.Event()

        def notify(_, data):
            try:
                queue.put_nowait(bytes(data))
            except asyncio.QueueFull:
                disconnected.set()

        windows = sys.platform == "win32"
        if windows:
            if get_pin is None:
                async def get_pin():
                    return await asyncio.to_thread(input, "PIN displayed on the Passport: ")
            await pair_windows(device.address, get_pin)
        async with BleakClient(device, pair=not windows, timeout=75,
                               disconnected_callback=lambda _: disconnected.set()) as client:
            await client.start_notify(TX, notify)
            self.client = client
            self.wifi_supported = False
            self.fast_pages = False
            self.page_lock = asyncio.Lock()
            self.report("Connected. Hold OK, speak, then release.")
            try:
                try:
                    await self.wifi_action('V')
                except Exception:
                    if not client.is_connected:
                        raise
                while not disconnected.is_set() and not stopped():
                    try:
                        packet = await asyncio.wait_for(queue.get(), 0.5)
                    except asyncio.TimeoutError:
                        continue
                    await self.handle(client, packet)
            finally:
                self.client = None
                self.cancel()
                self.recording = None


async def discover(address=None):
    def matches(device, adv):
        return SERVICE in adv.service_uuids and (not address or device.address.lower() == address.lower())
    return await BleakScanner.find_device_by_filter(matches, timeout=8)


def main():
    parser = argparse.ArgumentParser(description="Connect a Passport Voice device to Kimi Code")
    parser.add_argument("--env", type=Path, default=ROOT / ".env")
    parser.add_argument("--device", help="BLE address, if there are multiple Passports")
    parser.add_argument("--speech-model", default="base", help="Multilingual faster-whisper model")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--test-api", action="store_true")
    mode.add_argument("--prepare-speech", action="store_true")
    mode.add_argument("--scan", action="store_true")
    args = parser.parse_args()

    if args.scan:
        for device, adv in asyncio.run(BleakScanner.discover(timeout=6, return_adv=True)).values():
            if SERVICE in adv.service_uuids:
                print(device.address, device.name or adv.local_name or "Passport Voice")
        return
    speech = Speech(args.speech_model)
    if args.prepare_speech:
        speech.load()
        print("Speech model ready.")
        return
    kimi = Kimi(args.env)
    if args.test_api:
        answer, questions = kimi.ask("请用一句话说明智能硬件怎样与电脑交换信息。")
        pages = render("连接测试", answer)
        print(f"Kimi {kimi.model} OK, {len(pages)} rendered pages, {len(questions)} follow-ups.")
        return

    async def run():
        companion = Companion(kimi, speech)
        print("Preparing local speech recognition...")
        await asyncio.to_thread(speech.load)
        while True:
            print("Looking for Passport Voice...")
            try:
                device = await discover(args.device)
                if device:
                    print("If Windows asks for a PIN, use the code on the Passport screen.")
                    await companion.run_link(device)
            except Exception as error:
                print(f"Bluetooth link ended: {type(error).__name__}. Retrying.")
            await asyncio.sleep(2)

    try:
        asyncio.run(run())
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
