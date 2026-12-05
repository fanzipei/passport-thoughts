package io.github.passportlink.test;

public final class ThoughtPlainTextTest {
    public static void main(String[] args) {
        String markdown = "## 反馈\r\n**问题记录**\r\n联动展示需要改进。\r\n\r\n**待办**\r\n- [ ] 调整界面。";
        assert ThoughtPlainText.clean(markdown).equals("反馈\n问题记录\n联动展示需要改进。\n\n待办\n调整界面。");
        assert ThoughtPlainText.clean("1. 检查 **触发规则**\n2) 回归验证").equals("1、检查 触发规则\n2、回归验证");
        assert ThoughtPlainText.clean("示例（即 **）包含 my_file_name 和 3*4*5。")
                .equals("示例（即 **）包含 my_file_name 和 3*4*5。");
        assert ThoughtPlainText.clean("[文档](https://example.com/help) [2]").equals("文档 (https://example.com/help) [2]");
        assert ThoughtPlainText.clean("| 项目 | 结果 |\n|:---|---:|\n| 同步 | 正常 |")
                .equals("项目 · 结果\n\n同步 · 正常");
        assert ThoughtPlainText.clean(ThoughtPlainText.clean(markdown)).equals(ThoughtPlainText.clean(markdown));
        System.out.println("Thought plain text: PASS");
    }
}
