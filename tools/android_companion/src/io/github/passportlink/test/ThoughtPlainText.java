package io.github.passportlink.test;

import java.util.regex.Pattern;

final class ThoughtPlainText {
    static final String MODEL_FORMAT = "正文只用纯文本，用换行分段。禁止 Markdown 标题、加粗、列表、代码围栏和链接语法。";
    private static final Pattern FENCE = Pattern.compile("(?m)^\\h*(?:`{3,}|~{3,})[\\w.+-]*\\h*(?:\\n|$)");
    private static final Pattern SEPARATORS = Pattern.compile(
            "(?m)^\\h*(?:[-*_]{3,}|\\|?\\h*:?-{3,}:?(?:\\h*\\|\\h*:?-{3,}:?)+\\h*\\|?)\\h*$");
    private static final Pattern BLOCK_PREFIX = Pattern.compile(
            "(?m)^\\h*(?:(?:#{1,6}\\h+|>\\h*)+|[-+*]\\h+(?:\\[[ xX]\\]\\h+)?)");
    private static final Pattern LINK = Pattern.compile("!?\\[([^\\]\\n]*)\\]\\((https?://[^\\s)]+)\\)");
    private static final Pattern EMPHASIS = Pattern.compile(
            "(?<![\\\\*~])(\\*{2,3}|~~)(?![*~])(?=\\S)([^\\n]+?)(?<=\\S)\\1(?![*~])");
    private static final Pattern ITALIC = Pattern.compile(
            "(?<![\\\\A-Za-z0-9*])\\*(?!\\*)(?=\\S)([^\\n*]+?)(?<=\\S)\\*(?![A-Za-z0-9*])");
    private static final Pattern UNDERSCORE = Pattern.compile(
            "(?<![\\\\A-Za-z0-9_])(_{1,3})(?!_)(?=\\S)([^\\n]+?)(?<=\\S)\\1(?![A-Za-z0-9_])");
    private static final Pattern ORDERED_ITEM = Pattern.compile("(?m)^\\h*(\\d{1,3})[.)]\\h+");
    private static final Pattern INLINE_CODE = Pattern.compile("(`{1,2})([^`\\n]+)\\1");
    private static final Pattern TABLE_ROW = Pattern.compile("(?m)^\\h*\\|([^\\n]+)\\|\\h*$");

    private ThoughtPlainText() {}

    static String clean(String input) {
        String result = input.replace("\r\n", "\n").replace('\r', '\n');
        result = FENCE.matcher(result).replaceAll("");
        result = SEPARATORS.matcher(result).replaceAll("");
        result = BLOCK_PREFIX.matcher(result).replaceAll("");
        result = ORDERED_ITEM.matcher(result).replaceAll("$1、");
        result = LINK.matcher(result).replaceAll("$1 ($2)");
        result = INLINE_CODE.matcher(result).replaceAll("$2");
        result = EMPHASIS.matcher(result).replaceAll("$2");
        result = UNDERSCORE.matcher(result).replaceAll("$2");
        result = EMPHASIS.matcher(result).replaceAll("$2");
        result = ITALIC.matcher(result).replaceAll("$1");
        java.util.regex.Matcher rows = TABLE_ROW.matcher(result);
        StringBuffer plain = new StringBuffer();
        while (rows.find()) rows.appendReplacement(plain,
                java.util.regex.Matcher.quoteReplacement(rows.group(1).trim().replaceAll("\\h*\\|\\h*", " · ")));
        rows.appendTail(plain);
        return plain.toString().replaceAll("\\n\\h*\\n(?:\\h*\\n)+", "\n\n").trim();
    }
}
