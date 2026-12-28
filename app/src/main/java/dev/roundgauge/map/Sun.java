package dev.roundgauge.map;

/** Whether the sun is up. Plain Java, for test/SunTest.java. */
public final class Sun {
    private Sun() { }

    /** The height of the sun in degrees, exact to about half a degree */
    public static double height(long ms, double lat, double lon) {
        double days = ms / 86400000.0 - 10957.5; // since noon of January 1, 2000
        double mean = Math.toRadians(357.529 + 0.98560028 * days);
        double way = Math.toRadians(280.459 + 0.98564736 * days + 1.915 * Math.sin(mean) + 0.02 * Math.sin(2 * mean)), tilt = Math.toRadians(23.439);
        double up = Math.asin(Math.sin(tilt) * Math.sin(way)), right = Math.atan2(Math.cos(tilt) * Math.sin(way), Math.cos(way));
        double turn = Math.toRadians((280.46062 + 360.98564737 * days + lon) % 360) - right, la = Math.toRadians(lat);
        return Math.toDegrees(Math.asin(Math.sin(la) * Math.sin(up) + Math.cos(la) * Math.cos(up) * Math.cos(turn)));
    }

    public static boolean isUp(long ms, double lat, double lon) { return height(ms, lat, lon) > -0.8; }
}
