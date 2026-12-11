#!/usr/bin/env python3
"""The short-OK menu stays at three actions with no connection/font hints."""

import importlib.util
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("check_glyphs", ROOT / "tools" / "check_glyphs.py")
assert SPEC and SPEC.loader
GLYPHS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(GLYPHS)


class ThoughtMenuContractTest(unittest.TestCase):
    def test_three_actions_without_font_controls_or_connection_hints(self):
        source = (ROOT / "main" / "voice_qa.c").read_text(encoding="utf-8")
        self.assertIn('lv_label_set_text_fmt(message, "%s 返回\\n%s %s\\n%s 删除",', source)
        self.assertIn("if (button == BSP_BTN_DOWN && checklist_action < 2) checklist_action++;", source)
        self.assertIn(
            "if (button == BSP_BTN_DOWN && thought_choice < (confirm_delete ? 1 : 2)) thought_choice++;",
            source,
        )
        for removed in (
            "增加字体",
            "减小字体",
            "需要连接手机",
            "待办离线保存",
            "正在同步",
            "adjust_thought_font",
            "passport_menu_font",
            "send_packet('g'",
        ):
            self.assertNotIn(removed, source)

    def test_primary_menu_font_covers_every_remaining_menu_glyph(self):
        path = ROOT / "assets" / "fonts" / "passport_menu_20.c"
        covered = GLYPHS.font_codepoints(path.read_text(encoding="utf-8"), str(path))
        self.assertIsNotNone(covered)
        required = {ord(char) for char in "返回完成撤销删除置顶取消这条闪念？"}
        self.assertFalse(required - covered)
        source = (ROOT / "main" / "voice_qa.c").read_text(encoding="utf-8")
        self.assertIn("lv_obj_set_style_text_font(message, &passport_menu_20, 0);", source)

    def test_offline_pin_uses_the_durable_operation_queue(self):
        source = (ROOT / "main" / "voice_qa.c").read_text(encoding="utf-8")
        self.assertIn("offline_store_append(page_index, 0, operation, digest)", source)
        self.assertIn("thought_choice == 1 && edit_offline_pin()", source)
        self.assertIn("thought_offline_pinned(digest, page.index, page.rows == 2)", source)

    def test_thought_footer_is_centered_with_one_pixel_bottom_margin(self):
        source = (ROOT / "main" / "voice_qa.c").read_text(encoding="utf-8")
        self.assertIn("lv_obj_get_style_text_font(clock_label, LV_PART_MAIN)", source)
        self.assertIn("footer = label_at(16, BSP_LCD_H - clock_font->line_height - 1, 208", source)
        self.assertIn("lv_obj_set_style_text_align(footer, LV_TEXT_ALIGN_CENTER, 0);", source)
        self.assertIn('lv_label_set_text_fmt(footer, "%u / %u", page_index + 1, total);', source)
        session = (ROOT / "tools/android_companion/src/io/github/passportlink/test/ThoughtSession.java").read_text(
            encoding="utf-8"
        )
        self.assertIn("int total = Math.max(1, visible.size());", session)


if __name__ == "__main__":
    unittest.main()
