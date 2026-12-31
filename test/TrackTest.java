import dev.roundgauge.map.Track;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Checks how the GPX files of other apps are read. tools/test.sh runs it. */
public class TrackTest {
    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"test\" xmlns=\"http://www.topografix.com/GPX/1/1\">";

    private static Track read(String s) throws IOException { return Track.read(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8))); }

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static void refuses(String s) {
        try { read(s); } catch (IOException e) { return; }
        throw new AssertionError("took: " + s);
    }

    public static void main(String[] args) throws IOException {
        // Marks first, then one piece with heights and times. One hundredth of a degree of latitude is 1112 m
        Track t = read(HEAD + "<wpt lat=\"37.5\" lon=\"-122\"><name>Hard braking</name></wpt><trk><name>A &amp; B</name><trkseg>"
                + "<trkpt lat=\"37.00\" lon=\"-122.0\"><ele>12.5</ele><time>2026-01-01T12:00:00.500Z</time></trkpt><trkpt lat=\"37.01\" lon=\"-122.0\"><time>2026-01-01T12:01:00Z</time></trkpt>"
                + "<trkpt lat=\"37.02\" lon=\"-122.0\"><time>not a time</time></trkpt></trkseg></trk></gpx>");
        check(t.name.equals("A & B"), "name: " + t.name);
        check(t.pieces.size() == 1 && t.pieces.get(0).size() == 3 && t.pieces.get(0).get(1)[0] == 37.01 && t.pieces.get(0).get(1)[1] == -122, "points");
        check(Math.abs(t.meters - 2224) < 5, "meters: " + t.meters);
        check(Math.abs(t.seconds - 59.5) < 1e-6, "seconds: " + t.seconds);
        // Two pieces: the gap between them is no way. A piece with one point is nothing to draw
        t = read(HEAD + "<trk><trkseg><trkpt lat=\"1\" lon=\"2\"/><trkpt lat=\"1.01\" lon=\"2\"/></trkseg><trkseg><trkpt lat=\"5\" lon=\"2\"/></trkseg><trkseg><trkpt lat=\"3\" lon=\"2\"/><trkpt lat=\"3.01\" lon=\"2\"/></trkseg></trk></gpx>");
        check(t.pieces.size() == 2 && Math.abs(t.meters - 2224) < 5 && t.seconds == 0 && t.name.isEmpty(), "pieces: " + t.pieces.size() + ", " + t.meters);
        // A route instead of a track, with the prefix of a namespace
        t = read("<g:gpx xmlns:g=\"http://www.topografix.com/GPX/1/1\"><g:rte><g:name>Way</g:name><g:rtept lat=\"1\" lon=\"2\"><g:name>Start</g:name></g:rtept><g:rtept lat=\"1.01\" lon=\"2\"/></g:rte></g:gpx>");
        check(t.name.equals("Way") && t.pieces.size() == 1, "route: " + t.name);
        for (String no : new String[]{"", "hello", HEAD, HEAD + "</gpx>", HEAD + "<trk><trkseg><trkpt lat=\"x\" lon=\"2\"/></trkseg></trk></gpx>", HEAD + "<trk><trkseg><trkpt lat=\"1\"/></trkseg></trk></gpx>", HEAD + "<wpt lat=\"1\" lon=\"2\"/></gpx>"}) refuses(no);
        System.out.println("tracks: all checks passed");
    }
}
