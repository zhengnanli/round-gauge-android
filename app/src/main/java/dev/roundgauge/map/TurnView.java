package dev.roundgauge.map;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** The arrow of the next turn. */
final class TurnView extends View {
    private static final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), solid = new Paint(Paint.ANTI_ALIAS_FLAG);
    static {
        line.setColor(Color.WHITE);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(9);
        line.setStrokeJoin(Paint.Join.ROUND);
        solid.setColor(Color.WHITE);
    }
    private int type;

    TurnView(Context c) { super(c); }

    void show(int newType) { if (newType != type) { type = newType; invalidate(); } }

    /** The arrow for the gauge: 64 x 64 values of 4 bits, the left one of two in the low bits (MAP_ARROW in its main/map.h) */
    static byte[] forGauge(int type) {
        Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        draw(new Canvas(b), type);
        int[] p = new int[64 * 64];
        b.getPixels(p, 0, 64, 0, 0, 64, 64);
        b.recycle();
        byte[] out = new byte[p.length / 2];
        for (int i = 0; i < p.length; i++) out[i / 2] |= (byte) ((p[i] >>> 24) * (p[i] >> 16 & 255) / 255 >> 4 << 4 * (i % 2)); // white: 15
        return out;
    }

    /** Degrees to the right, for the types of Valhalla. */
    private static int angle(int type) {
        switch (type) {
            case 9: case 18: case 20: case 23: case 37: return 45;
            case 16: case 19: case 21: case 24: case 38: return -45;
            case 10: return 90;
            case 15: return -90;
            case 11: return 135;
            case 14: return -135;
            case 12: return 180;
            case 13: return -180;
            default: return 0;
        }
    }

    @Override protected void onDraw(Canvas c) {
        c.scale(getWidth() / 64f, getHeight() / 64f);
        draw(c, type);
    }

    private static void draw(Canvas c, int type) { // in a square of 64
        if (type >= 4 && type <= 6) { // the destination: a pin
            Path pin = new Path();
            pin.addCircle(32, 24, 17, Path.Direction.CW);
            pin.moveTo(17, 32);
            pin.lineTo(32, 60);
            pin.lineTo(47, 32);
            pin.close();
            c.drawPath(pin, solid);
            Paint hole = new Paint(Paint.ANTI_ALIAS_FLAG);
            hole.setColor(0xFF12052A);
            c.drawCircle(32, 24, 7, hole);
            return;
        }
        if (type == 26 || type == 27) { // roundabout
            c.drawArc(16, 12, 48, 44, 90, -270, false, line);
            c.drawLine(32, 44, 32, 62, line);
            head(c, 20, 28, -90);
            return;
        }
        if (type >= 18 && type <= 21) { // an exit: the road goes on, thin, and the way out is thick
            if (type == 19 || type == 21) c.scale(-1, 1, 32, 32);
            Paint road = new Paint(line);
            road.setColor(0x70FFFFFF);
            road.setStrokeWidth(8);
            c.drawLine(15, 62, 15, 3, road);
            Paint thick = new Paint(line);
            thick.setStrokeWidth(12);
            Path out = new Path();
            out.moveTo(15, 62);
            out.lineTo(15, 50);
            out.quadTo(16, 40, 24, 33);
            out.lineTo(42, 18);
            c.drawPath(out, thick);
            Path tip = new Path();
            tip.moveTo(61, 3);
            tip.lineTo(54, 34);
            tip.lineTo(31, 7);
            tip.close();
            c.drawPath(tip, solid);
            return;
        }
        int a = angle(type);
        Path way = new Path();
        if (Math.abs(a) == 180) {
            if (a > 0) c.scale(-1, 1, 32, 32);
            way.moveTo(46, 60);
            way.lineTo(46, 26);
            way.arcTo(18, 10, 46, 38, 0, -180, false);
            way.lineTo(18, 40);
            c.drawPath(way, line);
            head(c, 18, 40, 180);
            return;
        }
        double r = Math.toRadians(a);
        float x = 32 - (float) Math.sin(r) * 10, y = a == 0 ? 34 : 32, ex = x + (float) Math.sin(r) * 20, ey = y - (float) Math.cos(r) * 20;
        way.moveTo(x, 60);
        way.lineTo(x, y);
        way.lineTo(ex, ey);
        c.drawPath(way, line);
        head(c, ex, ey, a);
    }

    private static void head(Canvas c, float x, float y, float angle) {
        c.save();
        c.translate(x, y);
        c.rotate(angle);
        Path p = new Path();
        p.moveTo(-15, 2);
        p.lineTo(0, -16);
        p.lineTo(15, 2);
        p.close();
        c.drawPath(p, solid);
        c.restore();
    }
}
