package dev.roundgauge.map;

/**
 * Moves the car between the positions, which come once a second: along the route, or straight on. A damped spring closes
 * the gaps, so that neither the car nor the map jumps. main/map.c of the gauge does the same for the gauge.
 */
final class Motion {
    /** The last known position. On a route: the place on its line. Never changes, so that all threads may read it. */
    static final class Fix {
        final double lat, lon, bearing, speed; // degrees, m/s
        final double pace;                     // of a replay: how many times faster than the clock, 0: paused
        final Route route;                     // null: none, or the car is not on it
        final double done;                     // meters on the route
        final long at;                         // ms, elapsedRealtime
        Fix(double lat, double lon, double bearing, double speed, double pace, Route route, long at) {
            this.lat = route == null ? lat : route.onLat;
            this.lon = route == null ? lon : route.onLon;
            this.bearing = route == null ? bearing : route.onBearing;
            this.speed = speed; this.pace = pace; this.route = route; this.done = route == null ? 0 : route.done; this.at = at;
        }

        /** Where the car is now, if it drives on. */
        double[] now(long time) {
            double way = speed * pace * Math.min(2, Math.max(0, (time - at) / 1000.0));
            if (route != null) return route.drawnAt(done + way);
            double b = Math.toRadians(bearing);
            return new double[]{lat + way * Math.cos(b) / 111195, lon + way * Math.sin(b) / 111195 / Math.cos(Math.toRadians(lat)), bearing};
        }
    }

    private static final double TURN = 3, MOVE = 4; // stiffness, 1/s
    double lat, lon, bearing;
    private double north, east, turning; // m/s, degrees/s
    private boolean started;

    /** Returns false if the picture would not change. */
    boolean step(Fix fix, long time, double dt) {
        double[] to = fix.now(time);
        double ky = 111195, kx = ky * Math.cos(Math.toRadians(to[0])), y = (lat - to[0]) * ky, x = (lon - to[1]) * kx;
        if (!started || Math.hypot(x, y) > 150) {
            started = true;
            lat = to[0]; lon = to[1]; bearing = to[2];
            north = east = turning = 0;
            return true;
        }
        double b = Math.toRadians(to[2]), old = bearing, v = fix.speed * fix.pace, vy = v * Math.cos(b), vx = v * Math.sin(b);
        // The goal has moved on already; look at the distance before that
        double[] s = spring(y + vy * dt, north - vy, MOVE, dt), e = spring(x + vx * dt, east - vx, MOVE, dt);
        double[] t = spring(((bearing - to[2]) % 360 + 540) % 360 - 180, turning, TURN, dt);
        north = s[1] + vy;
        east = e[1] + vx;
        turning = t[1];
        double oldLat = lat, oldLon = lon;
        lat = to[0] + s[0] / ky;
        lon = to[1] + e[0] / kx;
        bearing = (to[2] + t[0] + 360) % 360;
        return Math.abs(lat - oldLat) * ky + Math.abs(lon - oldLon) * kx > 0.01 || Math.abs(bearing - old) > 0.02;
    }

    private static double[] spring(double off, double rate, double k, double dt) {
        double fade = Math.exp(-k * dt), pull = (rate + k * off) * dt;
        return new double[]{(off + pull) * fade, (rate - k * pull) * fade};
    }
}
