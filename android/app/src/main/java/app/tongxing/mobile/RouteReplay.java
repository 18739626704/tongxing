package app.tongxing.mobile;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;

/** A local, north-up sketch of one observed leg. No network or map SDK needed. */
final class RouteReplay extends View {
    private final float[] x, y;
    private final long[] times;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private float left, top, right, bottom;
    private int index;

    private RouteReplay(Activity activity, JSONArray points, RouteTimeline.Part part) {
        super(activity);
        density = getResources().getDisplayMetrics().density;
        int size = part.last() - part.first() + 1;
        x = new float[size];
        y = new float[size];
        times = new long[size];
        double lat = points.optJSONObject(part.first()).optDouble("latitude");
        double lon = points.optJSONObject(part.first()).optDouble("longitude");
        for (int i = 0; i < size; i++) {
            var point = points.optJSONObject(part.first() + i);
            x[i] = (float) ((point.optDouble("longitude") - lon) * Math.cos(Math.toRadians(lat)));
            y[i] = (float) (lat - point.optDouble("latitude"));
            times[i] = point.optLong("recordedAt");
            left = Math.min(left, x[i]);
            right = Math.max(right, x[i]);
            top = Math.min(top, y[i]);
            bottom = Math.max(bottom, y[i]);
        }
        setBackgroundColor(0xffeff6f0);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min((getWidth() - 44 * density) / Math.max(.000001f, right - left),
                (getHeight() - 44 * density) / Math.max(.000001f, bottom - top));
        float dx = (getWidth() - (left + right) * scale) / 2;
        float dy = (getHeight() - (top + bottom) * scale) / 2;
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(4 * density);
        for (int pass = 0; pass < 2; pass++) {
            pen.setColor(pass == 0 ? 0xffb9cec4 : 0xff14634b);
            path.rewind();
            path.moveTo(dx, dy);
            int end = pass == 0 ? x.length - 1 : index;
            for (int i = 1; i <= end; i++) path.lineTo(dx + x[i] * scale, dy + y[i] * scale);
            canvas.drawPath(path, pen);
        }
        pen.setStyle(Paint.Style.FILL);
        canvas.drawCircle(dx, dy, 5 * density, pen);
        pen.setColor(0xffffffff);
        canvas.drawCircle(dx + x[index] * scale, dy + y[index] * scale, 9 * density, pen);
        pen.setColor(0xffc26524);
        canvas.drawCircle(dx + x[index] * scale, dy + y[index] * scale, 6 * density, pen);
    }

    static void show(Activity activity, JSONArray points, RouteTimeline.Part part) {
        var view = new RouteReplay(activity, points, part);
        var box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(16 * view.density);
        box.setPadding(padding, padding, padding, 0);
        box.addView(view, -1, Math.round(212 * view.density));
        var text = new TextView(activity);
        text.setTextColor(0xff154735);
        text.setPadding(0, padding, 0, 0);
        box.addView(text);
        var bar = new SeekBar(activity);
        bar.setContentDescription("按采样点回放轨迹");
        bar.setMax(view.x.length - 1);
        box.addView(bar);
        var play = new Button(activity);
        play.setText("播放");
        box.addView(play);
        var clock = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
        var animation = ValueAnimator.ofInt(0, bar.getMax());
        animation.setInterpolator(new android.view.animation.LinearInterpolator());
        animation.addUpdateListener(a -> {
            int i = (int) a.getAnimatedValue();
            bar.setProgress(i);
            if (i == bar.getMax()) play.setText("重新播放");
        });
        Runnable update = () -> {
            view.index = bar.getProgress();
            text.setText(clock.format(new Date(view.times[view.index])) + "   ·   第 " + (view.index + 1)
                    + " / " + view.x.length + " 个点   ·   上北下南");
            view.invalidate();
        };
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) { update.run(); }
            @Override public void onStartTrackingTouch(SeekBar b) { animation.cancel(); play.setText("播放"); }
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        play.setOnClickListener(v -> {
            if (animation.isRunning()) { animation.cancel(); play.setText("继续播放"); return; }
            if (bar.getProgress() == bar.getMax()) bar.setProgress(0);
            animation.setIntValues(bar.getProgress(), bar.getMax());
            animation.setDuration(Math.max(1000, 15000L * (bar.getMax() - bar.getProgress()) / bar.getMax()));
            play.setText("暂停");
            animation.start();
        });
        update.run();
        var dialog = new AlertDialog.Builder(activity).setTitle("轨迹回放").setView(box)
                .setPositiveButton("关闭", null).create();
        dialog.setOnDismissListener(d -> animation.cancel());
        dialog.show();
    }
}
