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
        self.assertNotIn("ESP_SLEEP_WAKEUP_TIMER", self.source)

    def test_reminders_are_checked_after_boot_and_during_normal_operation(self) -> None:
        loop = function_body(self.source, "app_main")
        self.assertIn("check_reminders(wall_time)", loop)
        self.assertIn("ESP_SLEEP_WAKEUP_GPIO", self.source)

    def test_gpio_wake_requires_a_debounced_press_before_lighting_screen(self) -> None:
        loop = function_body(self.source, "app_main")
        self.assertNotIn(
            "wakeup == ESP_SLEEP_WAKEUP_GPIO && ignore_wake_press) set_screen_level",
            loop,
        )
        self.assertIn(
            "if (key.action == BSP_BTN_PRESS) set_screen_level(SCREEN_IDLE_BRIGHT)",
            loop,
        )


if __name__ == "__main__":
    unittest.main()
