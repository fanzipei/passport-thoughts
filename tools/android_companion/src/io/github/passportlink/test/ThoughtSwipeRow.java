package io.github.passportlink.test;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import java.util.function.Consumer;

final class ThoughtSwipeRow extends FrameLayout {
    private final View content, actions;
    private final Consumer<ThoughtSwipeRow> onReveal;
    private final int slop, maxActionWidth;
    private float downX, downY, startOffset;
    private boolean open, dragging, vertical;

    ThoughtSwipeRow(Context context, View content, View actions, int maxActionWidth, int actionHeight,
                    Consumer<ThoughtSwipeRow> onReveal) {
        super(context);
        this.content = content;
        this.actions = actions;
        this.onReveal = onReveal;
        this.maxActionWidth = maxActionWidth;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        addView(actions, new LayoutParams(maxActionWidth, actionHeight, Gravity.TOP | Gravity.RIGHT));
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        showActions(false);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        actions.getLayoutParams().width = Math.min(maxActionWidth, MeasureSpec.getSize(widthSpec) * 3 / 4);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (open && !dragging && w != oldW) content.setTranslationX(-actions.getLayoutParams().width);
    }

    void close() {
        if (open || dragging || content.getTranslationX() != 0f) settle(false);
    }

    boolean toggleActions() {
        if (!open) onReveal.accept(this);
        settle(!open);
        return true;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            dragging = vertical = false;
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !vertical && event.getPointerCount() == 1) {
            float dx = event.getX() - downX, dy = Math.abs(event.getY() - downY);
            if (dy > slop && dy >= Math.abs(dx)) vertical = true;
            if (shouldCapture(dx, dy, slop, open)) {
                dragging = true;
                onReveal.accept(this);
                content.animate().cancel();
                startOffset = content.getTranslationX();
                showActions(true);
                getParent().requestDisallowInterceptTouchEvent(true);
                drag(dx);
                return true;
            }
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!dragging) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: drag(event.getX() - downX); break;
            case MotionEvent.ACTION_UP:
                drag(event.getX() - downX);
                settle(shouldOpen(-content.getTranslationX(), actions.getWidth(), open));
                break;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN: settle(open); break;
            default: break;
        }
        return true;
    }

    private void drag(float distance) {
        content.setTranslationX(Math.min(0f, Math.max(-actions.getWidth(), startOffset + distance)));
    }

    static boolean shouldCapture(float dx, float dy, int slop, boolean open) {
        return Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) && (open || dx < 0);
    }

    static boolean shouldOpen(float offset, int width, boolean open) {
        return width > 0 && offset >= width * (open ? 0.70f : 0.30f);
    }

    private void showActions(boolean show) {
        actions.setVisibility(show ? VISIBLE : INVISIBLE);
        actions.setImportantForAccessibility(open ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    private void settle(boolean show) {
        dragging = false;
        open = show;
        content.animate().cancel();
        showActions(true);
        content.animate().translationX(show ? -actions.getWidth() : 0f).setDuration(160)
                .withEndAction(() -> showActions(open)).start();
    }
}
