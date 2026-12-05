package io.nekohasekai.sagernet.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.InputDevice;
import android.view.MotionEvent;

import io.github.rosemoe.sora.graphics.RectUtils;
import io.github.rosemoe.sora.text.Cursor;
import io.github.rosemoe.sora.util.LongArrayList;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.component.Magnifier;
import io.github.rosemoe.sora.widget.style.SelectionHandleStyle.HandleDescriptor;

public final class ConfigCodeEditor extends CodeEditor {
    private boolean rebuildingLayout;
    private Runnable layoutStateListener;
    private SearchHighlights searchHighlights;
    private RectF suppressedBounds = new RectF();
    private float handleOffsetX, handleOffsetY;
    private float handleDownX, handleDownY;
    private boolean draggingHandle, handleMoved;

    public interface SearchHighlights {
        void addForLine(int start, int end, LongArrayList positions);
    }

    public ConfigCodeEditor(Context context, AttributeSet attrs) {
        super(context, attrs);
        setSelectionHandleStyle(new ConfigEditorHandleStyle(getDpUnit()));
        setStickyTextSelection(true);
        // Enable the magnifier only where there is space above both visible endpoints.
        getComponent(Magnifier.class).setEnabled(false);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            draggingHandle = false;
            if (!isEnabled() || isFormatting() || event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                return super.onTouchEvent(event);
            }
            return onHandleTouchDown(event);
        }
        if (!draggingHandle) return super.onTouchEvent(event);

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            draggingHandle = false;
            getComponent(Magnifier.class).setEnabled(false);
            super.onTouchEvent(event);
            return true;
        }
        if (action != MotionEvent.ACTION_MOVE) return true;
        if (!handleMoved && event.getX() == handleDownX && event.getY() == handleDownY) return true;
        handleMoved = true;

        // Pass relative finger movement back to Sora. It still owns wrapping, endpoint
        // crossing, edge scroll, selection events and the contextual text action window.
        MotionEvent adjusted = MotionEvent.obtain(event);
        adjusted.offsetLocation(handleOffsetX, handleOffsetY);
        float earliestEndpoint = adjusted.getY();
        if (getCursor().isSelected()) {
            RectF left = getLeftHandleDescriptor().position;
            RectF right = getRightHandleDescriptor().position;
            if (!left.isEmpty()) earliestEndpoint = Math.min(earliestEndpoint, left.top);
            if (!right.isEmpty()) earliestEndpoint = Math.min(earliestEndpoint, right.top);
        }
        // Sora uses a 70dp popup above the handle. Hide it near the top or when its
        // vertical footprint could cover the other endpoint of a longer selection.
        getComponent(Magnifier.class).setEnabled(earliestEndpoint >= 70 * getDpUnit() + 2 * getRowHeight()
                && adjusted.getY() - earliestEndpoint <= getRowHeight() / 2f);
        try {
            return super.onTouchEvent(adjusted);
        } finally {
            adjusted.recycle();
        }
    }

    private boolean onHandleTouchDown(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        float slop = getDpUnit() * 7f; // Same additional hit area as Sora 0.23.4.
        if (RectUtils.contains(getRenderer().getVerticalScrollBarRect(), x, y, getDpUnit() * 10f)
                || getRenderer().getHorizontalScrollBarRect().contains(x, y)) {
            return super.onTouchEvent(event);
        }
        HandleDescriptor left = getLeftHandleDescriptor();
        HandleDescriptor right = getRightHandleDescriptor();
        HandleDescriptor insert = getInsertHandleDescriptor();
        HandleDescriptor target;
        if (!getCursor().isSelected()) {
            target = getEventHandler().shouldDrawInsertHandle() && hitDistance(insert.position, x, y, slop) < Float.POSITIVE_INFINITY
                    ? insert : null;
        } else {
            float leftDistance = hitDistance(left.position, x, y, slop);
            float rightDistance = hitDistance(right.position, x, y, slop);
            target = leftDistance <= rightDistance ? left : right;
            if (Float.isInfinite(Math.min(leftDistance, rightDistance))) target = null;
        }
        if (target == null) return super.onTouchEvent(event);

        // Sora's padded hit boxes can overlap and it checks left first. When the right
        // actually wins, hide the left bounds only during this synchronous DOWN.
        boolean suppressLeft = target == right && RectUtils.almostContains(left.position, x, y, slop);
        if (suppressLeft) {
            suppressedBounds.set(left.position);
            float outside = -2f * slop;
            left.position.set(outside, outside, outside, outside);
        }
        try {
            boolean handled = super.onTouchEvent(event);
            draggingHandle = getEventHandler().hasAnyHeldHandle();
            if (draggingHandle) {
                handleMoved = false;
                handleDownX = x;
                handleDownY = y;
                // Sora flips the visual handle type for RTL; the descriptor identity
                // still denotes the logical start or end.
                Cursor cursor = getCursor();
                boolean rtl = target != insert && (target == left
                        ? getText().isRtlAt(cursor.getLeftLine(), cursor.getLeftColumn())
                        : getText().isRtlAt(cursor.getRightLine(), cursor.getRightColumn()));
                boolean pointsLeft = (target == left) != rtl;
                RectF bounds = target.position;
                handleOffsetX = (target == insert ? bounds.centerX()
                        : pointsLeft ? bounds.right : bounds.left) - x;
                // Sora subtracts the hit height. Aim at the center of the visual row
                // rather than its bottom boundary, which belongs to the next row.
                handleOffsetY = bounds.bottom - getRowHeight() / 2f - y;
            }
            return handled;
        } finally {
            if (suppressLeft) left.position.set(suppressedBounds);
        }
    }

    private static float hitDistance(RectF bounds, float x, float y, float slop) {
        if (bounds.isEmpty() || !RectUtils.almostContains(bounds, x, y, slop)) {
            return Float.POSITIVE_INFINITY;
        }
        float dx = Math.max(0f, Math.max(bounds.left - x, x - bounds.right));
        float dy = Math.max(0f, Math.max(bounds.top - y, y - bounds.bottom));
        return dx * dx + dy * dy;
    }


    public void setSearchHighlights(SearchHighlights highlights) {
        if (searchHighlights == highlights) return;
        searchHighlights = highlights;
        invalidate();
    }

    @Override
    protected void computeMatchedPositions(int line, LongArrayList positions) {
        positions.clear();
        if (searchHighlights == null) return;
        int start = getText().getCharIndex(line, 0);
        searchHighlights.addForLine(start, start + getText().getColumnCount(line), positions);
    }

    @Override
    public void setText(CharSequence text, boolean reuseContentObject, Bundle extraArguments) {
        // Sora notifies listeners and restarts the IME before calling createLayout().
        setLayoutBusy(true);
        super.setText(text, reuseContentObject, extraArguments);
    }

    @Override
    protected void createLayout(boolean clearWordwrapCache) {
        // Sora 0.23.4 marks the editor busy only after the layout worker starts.
        // Mark it before the current cache is cleared instead (upstream a5c6f41564).
        if (getText() != null) setLayoutBusy(true);
        super.createLayout(clearWordwrapCache);
    }

    @Override
    public void setLayoutBusy(boolean busy) {
        // Old workers can still try to write the flag after they have been superseded.
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        super.setLayoutBusy(busy);
        if (rebuildingLayout == busy) return;
        rebuildingLayout = busy;
        if (layoutStateListener != null) layoutStateListener.run();
    }

    public boolean isRebuildingLayout() {
        return rebuildingLayout;
    }

    public void setLayoutStateListener(Runnable listener) {
        layoutStateListener = listener;
    }

    @Override
    public void cutText() {
        // A text-action popup can still hold a Cut action during a rebuild.
        if (isEditable()) super.cutText();
    }

    // A previously opened IME connection can call these through its context menu.
    @Override
    public void deleteText() {
        if (isEditable()) super.deleteText();
    }

    @Override
    public void undo() {
        if (isEditable()) super.undo();
    }

    @Override
    public void redo() {
        if (isEditable()) super.redo();
    }
}
