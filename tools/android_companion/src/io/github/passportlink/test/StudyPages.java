package io.github.passportlink.test;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;

final class StudyPages {
    static final int WIDTH = 216, HEIGHT = 232, BYTES = WIDTH * HEIGHT / 8;
    static final int LIBRARY = 8, DECK = 16, PREFETCH = 2, WIDE = 32, GRAY = 64, CHECKLIST = 128;
    static final int ROWS = 4;
    static final int DEFAULT_THOUGHT_SIZE = 23, MIN_THOUGHT_SIZE = 19, MAX_THOUGHT_SIZE = 26;
    private final Bitmap image;
    private final Canvas canvas;
    private final Paint line = new Paint();
    private final Rect imageArea = new Rect();

    private StudyPages() {
        this(WIDTH, HEIGHT);
    }

    private StudyPages(int width, int height) {
        image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        canvas = new Canvas(image);
        canvas.drawColor(Color.WHITE);
        line.setColor(Color.BLACK);
    }

    static byte[] thought(String summary, JSONArray items, String title, int size, boolean grayscale) {
        StudyPages page = thoughtPage(summary, items, title, size);
        return grayscale ? page.grayBytes() : page.bytes();
    }

    private static StudyPages thoughtPage(String summary, JSONArray items, String title, int size) {
        StudyPages page = new StudyPages();
        if (items.length() > 0) {
            TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            paint.setTextLocale(Locale.SIMPLIFIED_CHINESE);
            paint.setTextSize(size);
            if (title != null) page.block(title, 17, 0, 190, 27, size, true);
            for (int i = 0; i < Math.min(items.length(), ThoughtChecklist.PASSPORT_LIMIT); i++) {
                JSONObject item = items.optJSONObject(i);
                boolean done = item.optBoolean("done");
                paint.setColor(done ? 0xff777777 : Color.BLACK);
                int step = title == null ? 27 : 200 / Math.min(items.length(), ThoughtChecklist.PASSPORT_LIMIT);
                int top = title == null ? 8 + step * i : 27 + step * i;
                page.checkMark(18, top + 6, done, paint.getColor());
                paint.setStrikeThruText(done);
                String label = item.optString("text").replaceAll("\\s+", " ");
                page.canvas.save();
                page.canvas.clipRect(39, top, 209, top + step - 3);
                page.canvas.translate(39, top);
                StaticLayout layout = StaticLayout.Builder.obtain(label, 0, label.length(), paint, 170)
                        .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build();
                layout.draw(page.canvas);
                page.canvas.restore();
            }
            if (items.length() > ThoughtChecklist.PASSPORT_LIMIT) {
                paint.setStrikeThruText(false);
                paint.setColor(0xff777777);
                paint.setTextSize(11);
                page.canvas.drawText("更多待办在手机查看", 18, 231, paint);
            }
        } else if (summary == null) {
            page.block("还没有闪念", 10, 55, 196, 46, 26, true);
            page.block("按住 OK 一秒开始录音，松开即可保存。", 10, 112, 196, 93, 19, false);
        } else {
            page.block(summary, 10, 10, 196, 212, size, false);
        }
        return page;
    }

    // Match the fixed row spacing used by the device's checklist selection marker.
    static List<JSONObject> thoughtPages(List<JSONObject> notes, int size) {
        List<JSONObject> pages = new ArrayList<>();
        for (JSONObject note : notes) {
            JSONArray items = ThoughtChecklist.items(note);
            if (items.length() < 2) {
                pages.add(note);
                continue;
            }
            JSONArray chunk = new JSONArray();
            int tallest = 0;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                paint.setTextLocale(Locale.SIMPLIFIED_CHINESE);
                paint.setTextSize(size);
                String text = item.optString("text").replaceAll("\\s+", " ");
                StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, 170)
                        .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build();
                int first = 0;
                while (first < layout.getLineCount()) {
                    int last = first + 1;
                    while (last < layout.getLineCount() &&
                            layout.getLineBottom(last) - layout.getLineTop(first) <= 197) last++;
                    int height = layout.getLineBottom(last - 1) - layout.getLineTop(first) + 3;
                    if (chunk.length() > 0 && (chunk.length() == ThoughtChecklist.PASSPORT_LIMIT ||
                            Math.max(tallest, height) > 200 / (chunk.length() + 1))) {
                        pages.add(checklistPage(note, chunk));
                        chunk = new JSONArray();
                        tallest = 0;
                    }
                    try {
                        JSONObject part = new JSONObject(item.toString());
                        part.put("text", text.substring(layout.getLineStart(first), layout.getLineEnd(last - 1)));
                        chunk.put(part);
                    } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
                    tallest = Math.max(tallest, height);
                    first = last;
                }
            }
            if (chunk.length() > 0) pages.add(checklistPage(note, chunk));
        }
        return pages;
    }

    private static JSONObject checklistPage(JSONObject note, JSONArray items) {
        try {
            return new JSONObject(note.toString()).put("checklist", items).put("passport_checklist_page", true);
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private void checkMark(int x, int y, boolean done, int color) {
        Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
        mark.setColor(color);
        mark.setStyle(Paint.Style.STROKE);
        mark.setStrokeWidth(1.5f);
        if (done) {
            canvas.drawLine(x + 1, y + 7, x + 5, y + 11, mark);
            canvas.drawLine(x + 5, y + 11, x + 12, y + 2, mark);
        } else canvas.drawRect(x + 1, y + 1, x + 12, y + 12, mark);
    }

    static byte[] compactThought(String summary, JSONArray items, String title, int size, boolean grayscale) {
        StudyPages source = thoughtPage(summary, items, title, size);
        StudyPages page = new StudyPages(112, 116);
        page.canvas.drawBitmap(source.image, null, new Rect(0, 0, 112, 116), new Paint(Paint.FILTER_BITMAP_FLAG));
        source.image.recycle();
        return grayscale ? page.grayBytes() : page.bytes();
    }

    static byte[] library(JSONArray history, int page) {
        StudyPages out = new StudyPages();
        if (history.length() == 0)
            out.block("还没有主题。长按 OK 说出你想学什么，或在手机上输入。", 9, 55, 194, 110, 18, false);
        int count = Math.min(ROWS, history.length() - page * ROWS);
        for (int i = 0; i < count; i++) {
            JSONObject deck = history.optJSONObject(page * ROWS + i);
            int y = 36 + i * 46;
            out.hairline(16, y - 3, 211);
            out.block(deck.optString("title"), 17, y + 1, 193, 42, 21, true);
        }
        return out.bytes();
    }

    static byte[] slide(JSONObject deck, int index) {
        JSONArray cards = deck.optJSONArray("cards");
        JSONObject card = cards.optJSONObject(index);
        boolean landscape = isWide(card);
        StudyPages out = landscape ? new StudyPages(304, 232) : new StudyPages();
        int width = out.image.getWidth();
        out.block(card.optString("title"), 10, 5, width - 20, 46, 25, true);
        out.hairline(10, 53, width - 10);
        JSONObject table = card.optJSONObject("table"), math = card.optJSONObject("formula");
        JSONArray diagram = card.optJSONArray("diagram");
        if (table != null) out.table(table, card.optString("takeaway"));
        else if (math != null) out.formula(math, card);
        else if (card.has("image") && out.photo(card.optString("image"))) {
            out.block(card.optString("caption", card.optString("takeaway")), 10, 170, 196, 59, 18, true);
        } else if (diagram != null) out.diagram(diagram, card.optString("takeaway"));
        else out.body(card, 64);
        return out.bytes(landscape);
    }

    static boolean isWide(JSONObject card) {
        JSONObject table = card == null ? null : card.optJSONObject("table");
        JSONArray headers = table == null ? null : table.optJSONArray("headers");
        return headers != null && headers.length() >= 4;
    }

    private void body(JSONObject card, int top) {
        canvas.drawRect(6, top, 9, top + 55, line);
        block(card.optString("takeaway"), 15, top, 190, 59, 21, true);
        JSONArray points = card.optJSONArray("points");
        if (points == null) return;
        for (int i = 0; i < Math.min(2, points.length()); i++) {
            int y = top + 62 + i * 52;
            canvas.drawCircle(9, y + 9, 2.5f, line);
            block(points.optString(i), 17, y, 191, 49, 18, false);
        }
    }

    private void table(JSONObject table, String takeaway) {
        JSONArray headers = table.optJSONArray("headers"), rows = table.optJSONArray("rows");
        if (headers == null || rows == null || headers.length() == 0) return;
        int width = image.getWidth() - 24;
        int col = width / headers.length();
        for (int r = 0; r <= Math.min(4, rows.length()); r++) {
            JSONArray cells = r == 0 ? headers : rows.optJSONArray(r - 1);
            int y = 62 + r * 26;
            hairline(12, y, 12 + col * headers.length());
            for (int i = 0; i < headers.length(); i++) {
                int x = 12 + i * col;
                canvas.drawLine(x, y, x, y + 26, line);
                if (cells != null) block(cells.optString(i), x + 4, y + 3, col - 7, 22, 16, r == 0);
            }
            canvas.drawLine(12 + col * headers.length(), y, 12 + col * headers.length(), y + 26, line);
            if (r == Math.min(4, rows.length())) hairline(12, y + 26, 12 + col * headers.length());
        }
        block(takeaway, 15, 195, width - 6, 34, 16, false);
    }

    private void formula(JSONObject math, JSONObject card) {
        String numerator = math.optString("numerator"), denominator = math.optString("denominator");
        if (numerator.isEmpty() || denominator.isEmpty()) {
            block(math.optString("expression"), 13, 65, 190, 61, 25, true);
        } else {
            block(math.optString("left"), 8, 89, 43, 32, 23, true);
            block(numerator, 57, 63, 102, 31, 23, true);
            canvas.drawRect(54, 96, 160, 98, line);
            block(denominator, 57, 101, 102, 31, 23, true);
            block(math.optString("right"), 164, 89, 44, 32, 19, true);
        }
        block(card.optString("takeaway"), 12, 135, 192, 44, 18, true);
        JSONArray points = card.optJSONArray("points");
        if (points != null) {
            block(points.optString(0), 12, 178, 192, 25, 16, false);
            block(points.optString(1), 12, 204, 192, 25, 16, false);
        }
    }

    private boolean photo(String encoded) {
        try {
            byte[] compressed = Base64.decode(encoded, Base64.DEFAULT);
            Bitmap photo = BitmapFactory.decodeByteArray(compressed, 0, compressed.length);
            if (photo == null) return false;
            float scale = Math.min(190f / photo.getWidth(), 95f / photo.getHeight());
            float w = scale * photo.getWidth(), h = scale * photo.getHeight();
            canvas.drawBitmap(photo, null, new RectF((216 - w) / 2, 63, (216 + w) / 2, 63 + h), null);
            imageArea.set((int) ((216 - w) / 2), 63, (int) Math.ceil((216 + w) / 2), 63 + (int) Math.ceil(h));
            photo.recycle();
            return true;
        } catch (IllegalArgumentException ignored) { return false; }
    }

    private void diagram(JSONArray steps, String takeaway) {
        int y = 62;
        for (int i = 0; i < Math.min(3, steps.length()); i++) {
            line.setStyle(Paint.Style.STROKE);
            canvas.drawRoundRect(19, y, 197, y + 27, 4, 4, line);
            line.setStyle(Paint.Style.FILL);
            block((i + 1) + "  " + steps.optString(i), 27, y + 3, 161, 23, 15, true);
            if (i + 1 < steps.length()) block("↓", 104, y + 27, 18, 14, 12, true);
            y += 41;
        }
        block(takeaway, 10, 187, 196, 26, 14, false);
    }

    private void hairline(int x, int y, int end) {
        canvas.drawLine(x, y, end, y, line);
    }

    private void block(String text, int x, int y, int w, int h, int size, boolean strong) {
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.BLACK);
        paint.setTextLocale(Locale.SIMPLIFIED_CHINESE);
        paint.setTypeface(Typeface.create("sans-serif", strong ? Typeface.BOLD : Typeface.NORMAL));
        StaticLayout layout;
        do {
            paint.setTextSize(size);
            layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, w)
                    .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build();
            if (layout.getHeight() <= h || size <= 11) break;
            size--;
        } while (true);
        if (layout.getHeight() > h) {
            int lines = 1;
            while (lines < layout.getLineCount() && layout.getLineBottom(lines) <= h) lines++;
            layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, w)
                    .setIncludePad(false).setEllipsize(TextUtils.TruncateAt.END).setMaxLines(lines).build();
        }
        canvas.save();
        canvas.clipRect(x, y, x + w, y + h);
        canvas.translate(x, y);
        layout.draw(canvas);
        canvas.restore();
    }

    private byte[] bytes() {
        return bytes(false);
    }

    private byte[] grayBytes() {
        int width = image.getWidth(), height = image.getHeight();
        byte[] data = new byte[width * height / 4];
        int[] pixels = new int[width * height];
        image.getPixels(pixels, 0, width, 0, 0, width, height);
        // Thought pages render black text on white, so all three color channels agree.
        for (int i = 0; i < pixels.length; i++) {
            int shade = (3 * Color.red(pixels[i]) + 127) / 255;
            data[i / 4] |= (byte) (shade << (6 - 2 * (i % 4)));
        }
        image.recycle();
        return data;
    }

    private byte[] bytes(boolean rotate) {
        int originalWidth = image.getWidth(), originalHeight = image.getHeight();
        int width = rotate ? originalHeight : originalWidth, height = rotate ? originalWidth : originalHeight;
        byte[] data = new byte[width * height / 8];
        int[] pixels = new int[width * height];
        image.getPixels(pixels, 0, originalWidth, 0, 0, originalWidth, originalHeight);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int source = rotate ? (originalHeight - 1 - x) * originalWidth + y : y * width + x;
            int color = pixels[source];
            int shade = (54 * Color.red(color) + 183 * Color.green(color) + 19 * Color.blue(color)) >> 8;
            int threshold = imageArea.contains(source % originalWidth, source / originalWidth)
                    ? 32 + ((x & 1) * 2 + (y & 1) * 3) % 4 * 55 : 180;
            if (shade >= threshold) data[(y * width + x) / 8] |= 0x80 >> (x % 8);
        }
        image.recycle();
        return data;
    }
}
