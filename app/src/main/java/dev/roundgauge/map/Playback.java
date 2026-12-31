package dev.roundgauge.map;

/** The clock of a replay, as in a video player: it can run faster, stop, and jump. ms: any clock that only goes forward. Any thread may use it. */
final class Playback {
    static final int[] PACES = {1, 2, 4, 8};
    final double seconds; // of the whole drive
    private double from;  // seconds in the drive at the time "since"
    private long since;
    private int pace = 1;
    private boolean paused;

    Playback(double seconds, long ms) { this.seconds = seconds; since = ms; }

    /** Seconds in the drive. At its end it stays there. */
    synchronized double at(long ms) { return paused ? from : Math.min(seconds, from + (ms - since) / 1000.0 * pace); }

    synchronized boolean runs(long ms) { return !paused && at(ms) < seconds; }

    synchronized int pace() { return pace; }

    synchronized void seek(double to, long ms) { from = Math.max(0, Math.min(seconds, to)); since = ms; }

    /** Pause, or go on. After the end it starts again. */
    synchronized void toggle(long ms) {
        final boolean ran = runs(ms);
        final double now = at(ms);
        seek(!ran && now >= seconds ? 0 : now, ms);
        paused = ran;
    }

    /** The next speed, and after the last one the first */
    synchronized void faster(long ms) {
        seek(at(ms), ms);
        int i = 0;
        while (PACES[i] != pace) i++;
        pace = PACES[(i + 1) % PACES.length];
    }

    /** ms until the next position: one for each second of the drive, but not more than five a second */
    synchronized long untilNext(long ms) { return runs(ms) ? Math.max(200, 1000 / pace) : 1000; }

    /** Like 3:07 or 1:02:09 */
    static String clock(double seconds) {
        final int s = (int) seconds;
        return s < 3600 ? String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60) : String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }
}
