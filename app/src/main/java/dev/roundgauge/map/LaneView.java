package dev.roundgauge.map;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** The lanes before a turn; those of the route are bright. The bits are those of lane_t in main/map.h of the gauge. */
final class LaneView extends View {
    static final int GOOD = 128;
    private static final float[][] WAYS = {{-1, 0}, {-0.71f, -0.71f}, {0, -1}, {0.71f, -0.71f}, {1, 0}};
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private byte[] lanes = {};

    LaneView(Context c) {
        super(c);
        line.setStrokeWidth(5);
        line.setStrokeCap(Paint.Cap.ROUND);
    }

    void show(byte[] now) { if (!java.util.Arrays.equals(now, lanes)) { lanes = now; invalidate(); } }

    /** The same arrows as draw_lanes() in main/face_map.c of the gauge */
    @Override protected void onDraw(Canvas c) {
        c.scale(getHeight() / 40f, getHeight() / 40f);
        for (int i = 0; i < lanes.length; i++) {
            int all = lanes[i] & 127, left = all & 3, right = all & 24;
            line.setColor((lanes[i] & GOOD) != 0 ? 0xFFFFFFFF : 0x66FFFFFF);
            c.saveLayerAlpha(null, line.getAlpha()); // the parts of a dim arrow overlap
            line.setAlpha(255);
            float x = 20 + i * 38 + (left != 0 && right == 0 ? 4 : right != 0 && left == 0 ? -4 : 0), y = 20;
            if (all == 32) {
                c.drawLine(x + 6, y + 15, x + 6, y - 9, line);
                c.drawLine(x + 6, y - 9, x - 6, y - 9, line);
                c.drawLine(x - 6, y - 9, x - 6, y + 2, line);
                head(c, x - 6, y + 11, 0, 1);
            } else {
                boolean ahead = (all & 4) != 0;
                float bend = ahead && (all & 10) != 0 ? y + 10 : ahead || left != 0 && right != 0 || (all & 10) != 0 ? y + 4 : y - 4;
                c.drawLine(x, y + 15, x, ahead ? y - 7 : bend, line);
                if (ahead) head(c, x, y - 16, 0, -1);
                for (int k = 0; k < 5; k++) {
                    if (k == 2 || (all >> k & 1) == 0) continue;
                    float dx = WAYS[k][0], dy = WAYS[k][1];
                    c.drawLine(x, bend, x + dx * 8, bend + dy * 8, line);
                    head(c, x + dx * 17, bend + dy * 17, dx, dy);
                }
            }
            c.restore();
        }
    }

    private void head(Canvas c, float x, float y, float dx, float dy) {
        Path p = new Path();
        p.moveTo(x, y);
        p.lineTo(x - dx * 10 - dy * 7, y - dy * 10 + dx * 7);
        p.lineTo(x - dx * 10 + dy * 7, y - dy * 10 - dx * 7);
        p.close();
        c.drawPath(p, line);
    }
}
