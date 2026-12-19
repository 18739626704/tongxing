package app.tongxing.mobile;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;

/** A small tail keeps the coordinate exact, even when two badges fan apart. */
final class MapBadge {
    private MapBadge() {}

    static Bitmap make(float density, String glyph, boolean partner, int side) {
        int w = Math.round(100 * density);
        int h = Math.round(60 * density);
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.scale(w / 100f, h / 60f);
        float center = 50 + side * 23;
        Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        brush.setColor(0x33291b56);
        canvas.drawCircle(center, 27, 23, brush);
        Path tip = new Path();
        tip.moveTo(center - 10, 36);
        tip.lineTo(50, 58);
        tip.lineTo(center + 10, 36);
        tip.close();
        brush.setColor(0xffffffff);
        canvas.drawPath(tip, brush);
        canvas.drawCircle(center, 24, 22, brush);
        int tint = partner ? 0xffd43b6b : 0xff5942ce;
        brush.setColor(tint);
        canvas.drawCircle(center, 24, 19, brush);
        canvas.drawCircle(50, 57, 3, brush);
        brush.setColor(0xffffffff);
        brush.setTextAlign(Paint.Align.CENTER);
        brush.setTextSize(17);
        brush.setTypeface(Typeface.DEFAULT_BOLD);
        canvas.drawText(glyph, center, 24 - (brush.ascent() + brush.descent()) / 2, brush);
        return bitmap;
    }
}
