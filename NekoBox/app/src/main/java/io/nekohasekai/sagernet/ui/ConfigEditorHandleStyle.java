package io.nekohasekai.sagernet.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

import androidx.annotation.NonNull;

import io.github.rosemoe.sora.widget.style.SelectionHandleStyle;

final class ConfigEditorHandleStyle implements SelectionHandleStyle {
    private static final int SELECTION_ALPHA = 160;
    private static final int INSERTION_ALPHA = 230;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path side = new Path();
    private final Path insert = new Path();
    private final float dp;
    private int alpha = 255;
    private float scale = 1f;

    ConfigEditorHandleStyle(float dp) {
        this.dp = dp;
        // One filled contour to avoid double alpha at the join. Mirror it for the end handle.
        side.moveTo(0f, 0f);
        side.cubicTo(-3f, 1f, -11f, 2f, -11f, 6.5f);
        side.cubicTo(-11f, 9f, -8.5f, 11f, -5.5f, 11f);
        side.cubicTo(-2f, 11f, 0f, 8.5f, 0f, 5.5f);
        side.close();

        insert.moveTo(0f, 0f);
        insert.cubicTo(2f, 3f, 6.5f, 6f, 6.5f, 9.5f);
        insert.cubicTo(6.5f, 13f, 3.5f, 15f, 0f, 15f);
        insert.cubicTo(-3.5f, 15f, -6.5f, 13f, -6.5f, 9.5f);
        insert.cubicTo(-6.5f, 6f, -2f, 3f, 0f, 0f);
        insert.close();
    }

    @Override
    public void draw(@NonNull Canvas canvas, int type, float x, float y, int rowHeight, int color,
                     @NonNull HandleDescriptor descriptor) {
        if (type == HANDLE_TYPE_UNDEFINED || scale <= 0f) {
            descriptor.setEmpty();
            return;
        }
        boolean insertion = type == HANDLE_TYPE_INSERT;
        boolean left = type == HANDLE_TYPE_LEFT;
        float size = dp * scale;
        paint.setColor(color);
        paint.setAlpha(Math.round(Color.alpha(color) * (alpha / 255f)
                * (insertion ? INSERTION_ALPHA : SELECTION_ALPHA) / 255f));
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.scale(left || insertion ? size : -size, size);
        canvas.drawPath(insertion ? insert : side, paint);
        canvas.restoreToCount(save);

        // Preserve the true hit bounds. ConfigCodeEditor already offsets the drag to the
        // text anchor; CENTER tells Sora not to apply a second horizontal offset (including
        // during edge scroll or after the two endpoints swap roles).
        float width = (insertion ? 6.5f : 11f) * size;
        descriptor.set(left || insertion ? x - width : x, y,
                left ? x : x + width, y + (insertion ? 15f : 11f) * size, ALIGN_CENTER);
    }

    @Override
    public void setAlpha(int alpha) {
        this.alpha = alpha;
    }

    @Override
    public void setScale(float scale) {
        this.scale = scale;
    }
}
