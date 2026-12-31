package dev.roundgauge.map;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** The way in a GPX file (https://www.topografix.com/gpx.asp) of another app. Plain Java, so that it can be tested on the desktop (test/TrackTest.java). */
public final class Track {
    public String name = "";
    public double meters, seconds;                               // seconds: 0 when the file has no times
    public final List<List<double[]>> pieces = new ArrayList<>(); // latitude, longitude

    private Track() {}

    public static Track read(InputStream in) throws IOException {
        Track t = new Track();
        try {
            SAXParserFactory f = SAXParserFactory.newInstance();
            f.setNamespaceAware(true);
            f.newSAXParser().parse(in, t.new Reader());
        } catch (SAXException | ParserConfigurationException | NumberFormatException e) { throw new IOException("This is no GPX file", e); }
        t.pieces.removeIf(p -> p.size() < 2);
        if (t.pieces.isEmpty()) throw new IOException("This file has no way");
        for (List<double[]> p : t.pieces) for (int i = 1; i < p.size(); i++) t.meters += Route.meters(p.get(i - 1)[0], p.get(i - 1)[1], p.get(i)[0], p.get(i)[1]);
        return t;
    }

    private final class Reader extends DefaultHandler {
        private final List<String> in = new ArrayList<>(); // the elements around this one
        private final StringBuilder text = new StringBuilder();
        private Instant first;

        @Override public void startElement(String uri, String e, String q, Attributes a) throws SAXException {
            in.add(e);
            text.setLength(0);
            if (e.equals("trkseg") || e.equals("rte")) pieces.add(new ArrayList<>());
            if (!e.equals("trkpt") && !e.equals("rtept")) return;
            if (pieces.isEmpty() || a.getValue("lat") == null || a.getValue("lon") == null) throw new SAXException("a point without a place");
            pieces.get(pieces.size() - 1).add(new double[]{Double.parseDouble(a.getValue("lat")), Double.parseDouble(a.getValue("lon"))});
        }

        @Override public void characters(char[] c, int start, int length) { text.append(c, start, length); }

        @Override public void endElement(String uri, String e, String q) {
            in.remove(in.size() - 1);
            String around = in.isEmpty() ? "" : in.get(in.size() - 1);
            if (e.equals("name") && name.isEmpty() && (around.equals("trk") || around.equals("rte") || around.equals("metadata"))) name = text.toString().trim();
            if (e.equals("time") && around.equals("trkpt")) try {
                Instant now = Instant.parse(text.toString().trim());
                if (first == null) first = now;
                seconds = Math.max(seconds, (now.toEpochMilli() - first.toEpochMilli()) / 1000.0);
            } catch (DateTimeParseException wrong) { /* the way counts, not the time */ }
        }

        @Override public InputSource resolveEntity(String id, String address) { return new InputSource(new StringReader("")); } // the file opens nothing else
    }
}
