package dev.roundgauge.map;

import java.util.ArrayList;
import java.util.List;

/** The clock of a replay, and where the car is then. */
public final class PlaybackTest {
    private static void check(boolean yes, String what) { if (!yes) { System.err.println("failed: " + what); System.exit(1); } }
    private static void near(double a, double b, String what) { check(Math.abs(a - b) < 1e-6, what + ": " + a + ", not " + b); }

    public static void main(String[] none) throws Exception {
        Playback p = new Playback(100, 5000);
        near(p.at(5000), 0, "start");
        near(p.at(15000), 10, "10 s later");
        check(p.untilNext(15000) == 1000 && p.pace() == 1, "one position a second");
        p.faster(15000); // 2x
        near(p.at(15000), 10, "a new speed does not jump");
        near(p.at(20000), 20, "2x");
        p.toggle(20000);
        check(!p.runs(20000), "paused");
        near(p.at(90000), 20, "paused");
        p.seek(50, 90000);
        near(p.at(95000), 50, "moved while paused");
        p.toggle(95000);
        near(p.at(100000), 60, "goes on at 2x");
        p.faster(100000);
        p.faster(100000); // 8x
        check(p.pace() == 8 && p.untilNext(100000) == 200, "8x: five positions a second");
        near(p.at(101000), 68, "8x");
        near(p.at(200000), 100, "stays at the end");
        check(!p.runs(200000), "the end");
        p.toggle(200000);
        near(p.at(200000), 0, "starts again");
        check(p.runs(200000), "starts again");
        p.faster(201000);
        check(p.pace() == 1, "after 8x comes 1x");
        near(p.at(201000), 8, "keeps the place");
        p.seek(-3, 201000);
        near(p.at(201000), 0, "not before the start");
        p.seek(1e9, 201000);
        near(p.at(201000), 100, "not after the end");
        check(Playback.clock(187.9).equals("3:07") && Playback.clock(3729).equals("1:02:09") && Playback.clock(0).equals("0:00"), "clock");

        // 100 m to the north at 10 m/s, then 100 m at 20 m/s
        List<double[]> points = new ArrayList<>();
        for (int i = 0; i < 3; i++) points.add(new double[]{37 + i * 100 / 111320.0, -122, i == 0 ? 10 : 20});
        DemoDrive d = new DemoDrive(points);
        near(d.seconds(), 15, "seconds of the drive");
        d.at(5);
        near((d.latitude - 37) * 111320, 50, "place");
        near(d.speed, 10, "speed");
        d.at(12.5);
        near((d.latitude - 37) * 111320, 150, "place");
        d.at(99);
        near((d.latitude - 37) * 111320, 200, "the end");

        // On the map the car goes as far as the clock of the replay says, and the number stays that of the drive
        Motion.Fix f = new Motion.Fix(37, -122, 0, 10, 4, null, 0);
        near((f.now(500)[0] - 37) * 111195, 20, "4x on the map");
        near(f.speed, 10, "the speed that is shown");
        near(new Motion.Fix(37, -122, 0, 10, 0, null, 0).now(900)[0], 37, "paused on the map");
        System.out.println("playback: all checks passed");
    }
}
