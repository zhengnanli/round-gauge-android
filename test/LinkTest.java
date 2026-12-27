import dev.roundgauge.map.GoogleLink;

/** Checks how the links of Google Maps are read. tools/test.sh runs it. */
public class LinkTest {
    private static void check(String link, String name, double lat, double lon) {
        GoogleLink g = GoogleLink.read(link);
        boolean ok = g == null ? name == null : g.name.equals(name) && (Double.isNaN(lat) ? !g.known() : Math.abs(g.lat - lat) < 1e-6 && Math.abs(g.lon - lon) < 1e-6);
        if (ok) return;
        System.out.println("failed: " + link + " -> " + g);
        System.exit(1);
    }

    public static void main(String[] args) {
        String maps = "https://www.google.com/maps";
        check(maps + "/place/Golden+Gate+Bridge+%26+Park/@37.1,-120.2,7z/data=!4m7!3m6!1s0x80:0x4c!8m2!3d37.8199286!4d-122.4782551!16s", "Golden Gate Bridge & Park", 37.8199286, -122.4782551);
        check(maps + "/@37.8199286,-122.4782551,15z", "", 37.8199286, -122.4782551);
        check(maps + "/search/?api=1&query=37.81%2C-122.47", "", 37.81, -122.47);
        check("https://maps.google.com/?q=37.81,-122.47", "", 37.81, -122.47);
        check("https://maps.google.com/?q=Pier+39,+39+Pier+St,+San+Francisco&ftid=0x80:0x4c", "Pier 39, 39 Pier St, San Francisco", Double.NaN, 0);
        check(maps + "/dir/A/B/@37.7,-122.4,12z/data=!4m14!4m13!1m5!1m1!1s0x1!2m2!1d-122.41!2d37.77!1m5!1m1!1s0x2!2m2!1d-122.47!2d37.81!3e0", "", 37.81, -122.47);
        check(maps + "/place/Somewhere/@37.7,-122.4,12z", "Somewhere", Double.NaN, 0);
        check("https://consent.google.com/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FX%2Fdata%3D!3d37.81!4d-122.47&gl=DE", "X", 37.81, -122.47);
        check("https://maps.app.goo.gl/AbCdEf", null, 0, 0);
        if (!"39 Pier Street".equals(GoogleLink.read("https://maps.google.com/?q=Pier+39,+39+Pier+St,+San+Francisco").words())
                || !"https://maps.app.goo.gl/AbCdEf?g_st=ac".equals(GoogleLink.in("Pier 39\nhttps://maps.app.goo.gl/AbCdEf?g_st=ac"))
                || GoogleLink.in("https://google.evil.example/maps/x") != null || GoogleLink.in("https://www.google.com.evil.example/maps/x") != null
                || GoogleLink.in("https://www.google.com/search?q=maps") != null || GoogleLink.in("https://www.google.co.uk/maps/x") == null) {
            System.out.println("failed: words or link in a text");
            System.exit(1);
        }
        System.out.println("links: all checks passed");
    }
}
