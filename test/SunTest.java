import dev.roundgauge.map.Sun;
import java.time.Instant;

/** Checks the sun against the published times of San Francisco and Sydney. */
public class SunTest {
    private static void check(String when, double lat, double lon, boolean up) {
        if (Sun.isUp(Instant.parse(when).toEpochMilli(), lat, lon) == up) return;
        System.out.println("failed: " + when);
        System.exit(1);
    }
    public static void main(String[] args) {
        // San Francisco on June 21, 2026: 5:48 to 20:35 (UTC-7); December 21: 7:21 to 16:54 (UTC-8)
        double lat = 37.7749, lon = -122.4194;
        check("2026-06-21T12:40:00Z", lat, lon, false); check("2026-06-21T12:56:00Z", lat, lon, true);
        check("2026-06-22T03:27:00Z", lat, lon, true); check("2026-06-22T03:43:00Z", lat, lon, false);
        check("2026-12-21T15:13:00Z", lat, lon, false); check("2026-12-21T15:29:00Z", lat, lon, true);
        check("2026-12-22T00:46:00Z", lat, lon, true); check("2026-12-22T01:02:00Z", lat, lon, false);
        // Sydney, noon and midnight
        check("2026-03-20T02:00:00Z", -33.87, 151.21, true); check("2026-03-20T14:00:00Z", -33.87, 151.21, false);
        System.out.println("sun: all checks passed");
    }
}
