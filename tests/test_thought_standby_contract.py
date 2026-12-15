#!/usr/bin/env python3
"""Static contracts for Thoughts' key-only deep-sleep wake policy."""

from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]


def function_body(source: str, name: str) -> str:
    match = re.search(rf"\b{re.escape(name)}\s*\([^;]*?\)\s*\{{", source)
    if not match:
        raise AssertionError(f"function not found: {name}")
    start = match.end() - 1
    depth = 0
    for index in range(start, len(source)):
        if source[index] == "{":
            depth += 1
        elif source[index] == "}":
            depth -= 1
            if depth == 0:
                return source[start + 1:index]
    raise AssertionError(f"function is unterminated: {name}")


class ThoughtStandbyContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.source = (ROOT / "main" / "voice_qa.c").read_text(encoding="utf-8")
        cls.standby = function_body(cls.source, "enter_standby")

    def test_gpio_function_keys_are_the_only_armed_wakeup_source(self) -> None:
        self.assertIn("esp_deep_sleep_enable_gpio_wakeup", self.standby)
        self.assertIn("BSP_BTN_GPIO", self.standby)
        self.assertNotIn("esp_sleep_enable_timer_wakeup", self.standby)
        self.assertNotIn("next_reminder", self.standby)

    def test_no_other_application_path_arms_a_timer_wakeup(self) -> None:
        self.assertNotIn("esp_sleep_enable_timer_wakeup", self.source)
        self.assertEqual(self.source.count("ESP_SLEEP_WAKEUP_TIMER"), 1)

    def test_deep_sleep_clears_idf_timer_without_tickless_rearming_it(self) -> None:
        sequence = [
            "esp_deep_sleep_enable_gpio_wakeup(",
            "esp_pm_lock_acquire(lit_screen_lock)",
            "esp_sleep_disable_wakeup_source(ESP_SLEEP_WAKEUP_TIMER)",
            "result != ESP_OK && result != ESP_ERR_INVALID_STATE",
            "standby_state.shutting_down = true",
            "nimble_port_stop()",
            "esp_deep_sleep_start()",
        ]
        offsets = [self.standby.index(step) for step in sequence]
        self.assertEqual(offsets, sorted(offsets))
        self.assertIn("esp_pm_lock_release(lit_screen_lock)", self.standby[offsets[3]:offsets[4]])
        self.assertNotIn("esp_pm_lock_release", self.standby[offsets[4]:])

    def test_reminders_are_checked_after_boot_and_during_normal_operation(self) -> None:
        loop = function_body(self.source, "app_main")
        self.assertIn("check_reminders(wall_time)", loop)
        self.assertIn("ESP_SLEEP_WAKEUP_GPIO", self.source)

    def test_gpio_key_wakeup_preserves_automatic_light_sleep(self) -> None:
        loop = function_body(self.source, "app_main")
        self.assertIn("bsp_button_enable_light_sleep_wakeup()", loop)
        self.assertIn(".light_sleep_enable = gpio_light_wakeup && lit_screen_lock", loop)
        self.assertIn("gpio_light_wakeup = bsp_button_enable_light_sleep_wakeup() == ESP_OK", loop)
        self.assertIn("esp_deep_sleep_enable_gpio_wakeup", self.standby)

    def test_light_sleep_gpio_wake_waits_for_debounced_press(self) -> None:
        callback = function_body(self.source, "light_sleep_exit_cb")
        self.assertIn("if (sleep_time_us <= 0) return ESP_OK", callback)
        self.assertIn("light_key_causes = causes", callback)
        self.assertLess(callback.index("if (!(causes & BIT(ESP_SLEEP_WAKEUP_GPIO))) return ESP_OK"),
                        callback.index("xTaskNotifyGive"))
        self.assertIn("if (app_task) xTaskNotifyGive(app_task)", callback)
        loop = function_body(self.source, "app_main")
        self.assertIn(".exit_cb = light_sleep_exit_cb", loop)
        self.assertIn("esp_pm_light_sleep_register_cbs", loop)
        self.assertIn("if (light_key_causes)", loop)
        self.assertIn("esp_sleep_get_wakeup_causes()", loop)
        self.assertIn("esp_sleep_get_wakeup_causes()", callback)
        self.assertIn("standby_state.light_gpio_wakes++", loop)
        wake = loop[loop.index("if (light_key_causes)"):loop.index("voice_network_status_t wifi")]
        self.assertNotIn("screen_wake_pending = true", wake)
        self.assertIn("power_key_wake_confirmed(bsp_button_wake_samples())", loop)
        self.assertIn("from_sleep && !standby_wake", loop)
        self.assertLess(self.standby.index("bsp_button_capture_next_wake()"),
                        self.standby.index("esp_deep_sleep_start()"))
        self.assertIn("last_activity = xTaskGetTickCount()", loop)
        self.assertIn("set_screen_level(SCREEN_IDLE_BRIGHT)", loop)
        defaults = (ROOT / "sdkconfig.defaults").read_text(encoding="utf-8")
        self.assertIn("CONFIG_PM_LIGHT_SLEEP_CALLBACKS=y", defaults)

    def test_gpio_wake_restores_screen_without_a_second_press(self) -> None:
        loop = function_body(self.source, "app_main")
        self.assertIn(
            "power_boot_stays_dark(usb_serial_jtag_is_connected(), standby_restart,\n"
            "                                                   standby_wake)",
            loop,
        )
        self.assertIn("Function-key wake confirmed; restoring the saved page", loop)
        self.assertIn("(wake_causes & BIT(ESP_SLEEP_WAKEUP_GPIO))", loop)
        self.assertIn("bool screen_wake_pending = !silent_boot && screen_level == SCREEN_IDLE_OFF", loop)
        self.assertLess(loop.index("show_backup_page(saved_page"), loop.index("if (screen_wake_pending)"))

    def test_screen_wake_survives_a_failed_display_restore(self) -> None:
        loop = function_body(self.source, "app_main")
        self.assertIn("if (ignore_wake_press && key.action == BSP_BTN_PRESS) wake_keys", loop)
        self.assertRegex(
            loop, r"if \(key.action == BSP_BTN_PRESS && screen_level == SCREEN_IDLE_OFF\)\s*\{\s+"
            r"wake_trace.dark_presses\+\+;\s+"
            r"screen_wake_pending = true;",
        )
        self.assertIn("screen_wake_pending = screen_level == SCREEN_IDLE_OFF", loop)
        self.assertIn("battery_at = last_activity;", loop)
        self.assertIn("const bool busy = hold != 0 || screen_wake_pending", loop)
        display = function_body(self.source, "set_screen_level")
        self.assertIn("error = bsp_display_backlight(SCREEN_BRIGHTNESS)", display)
        self.assertLess(display.index("if (error != ESP_OK)"), display.index("wake_trace.visible++"))

    def test_wake_renders_in_lvgl_task_before_enabling_the_panel(self) -> None:
        display = function_body(self.source, "set_screen_level")
        create = function_body(self.source, "create_screen")
        complete = function_body(self.source, "wake_frame_rendered")
        self.assertNotIn("lv_refr_now", self.source)
        self.assertIn("wake_frame_rendered, LV_EVENT_REFR_READY", create)
        self.assertIn("wake_frame == FRAME_WAITING", complete)
        self.assertLess(display.index("esp_pm_lock_acquire"), display.index("lv_timer_ready(refresh)"))
        self.assertLess(display.index("wake_frame != FRAME_READY"), display.index("bsp_display_set_enabled(true)"))


if __name__ == "__main__":
    unittest.main()
