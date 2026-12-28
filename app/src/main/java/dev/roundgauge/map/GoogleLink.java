package dev.roundgauge.map;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The place that a link of Google Maps points to. A short link needs the internet: Google says where it leads. */
public final class GoogleLink {
    private static final String LAND = "\\.(?:com?\\.)?[a-z]{2,3}"; // .com, .de, .co.uk
    private static final Pattern LINK = Pattern.compile("https?://(?:maps\\.app\\.goo\\.gl/|goo\\.gl/maps/|maps\\.google" + LAND + "[/?]|(?:www\\.)?google" + LAND + "/maps\\b)\\S*");
    private static final String NUMBER = "(-?\\d{1,3}\\.\\d+)", COMMA = "(?:,|%2C)\\s*";
    private static final Pattern PIN = Pattern.compile("!3d" + NUMBER + "!4d" + NUMBER), STOP = Pattern.compile("!1d" + NUMBER + "!2d" + NUMBER),
            ASKED = Pattern.compile("[?&](?:q|query|destination|daddr|ll|center)=(?:loc:)?" + NUMBER + COMMA + NUMBER), VIEW = Pattern.compile("/@" + NUMBER + "," + NUMBER),
            WORDS = Pattern.compile("[?&](?:q|query|destination|daddr)=([^&#]+)"), NAME = Pattern.compile("/maps/(?:place|search)/([^/@?]+)"),
            BARE = Pattern.compile("^\\s*" + NUMBER + ",\\s*" + NUMBER + "\\s*$"),
            ID = Pattern.compile("[?&]ftid=0x([0-9a-f]{1,16}):"), DEGREES = Pattern.compile("^[\\s(]*" + NUMBER + "\\s*\u00b0?\\s*([NS]?)[,\\s]\\s*" + NUMBER + "\\s*\u00b0?\\s*([EW]?)[\\s)]*$"),
            MINUTES = Pattern.compile("^\\s*(\\d{1,2})\u00b0\\s*(\\d{1,2})['\u2032\u2019]\\s*([\\d.]+)[\"\u2033\u201d]\\s*([NS])[,\\s]+(\\d{1,3})\u00b0\\s*(\\d{1,2})['\u2032\u2019]\\s*([\\d.]+)[\"\u2033\u201d]\\s*([EW])\\s*$");

    public final String name;     // "" when the link has none
    public final double lat, lon; // NaN: only the name is known

    public final double[] around; // latitude and longitude, a few kilometers wrong at most; null: not known

    private GoogleLink(String name, double lat, double lon, double[] around) { this.name = name; this.lat = lat; this.lon = lon; this.around = around; }

    public boolean known() { return !Double.isNaN(lat); }

    /** The first link of Google Maps in a text, or null */
    public static String in(String text) {
        Matcher m = LINK.matcher(text == null ? "" : text);
        return m.find() ? m.group() : null;
    }

    /** What the address itself says; null when it has no place. */
    public static GoogleLink read(String link) {
        if (link.contains("consent.google.")) link = decode(link.replaceFirst(".*[?&]continue=([^&]*).*", "$1"));
        String name = "";
        Matcher m = NAME.matcher(link);
        if (m.find()) name = decode(m.group(1));
        else if ((m = WORDS.matcher(link)).find()) name = decode(m.group(1));
        Matcher bare = BARE.matcher(name);
        double[] at = null;
        if (bare.find()) { at = new double[]{Double.parseDouble(bare.group(1)), Double.parseDouble(bare.group(2))}; name = ""; }
        if ((m = PIN.matcher(link)).find()) at = pair(m, false);
        else if ((m = STOP.matcher(link)).find()) { do at = pair(m, true); while (m.find()); } // the last stop; longitude first
        else if (at == null && (m = ASKED.matcher(link)).find()) at = pair(m, false);
        else if (at == null && name.isEmpty() && (m = VIEW.matcher(link)).find()) at = pair(m, false);
        if (at != null && Math.abs(at[0]) <= 85 && Math.abs(at[1]) <= 180) return new GoogleLink(name, at[0], at[1], at);
        if (name.isEmpty()) return null;
        return new GoogleLink(name, Double.NaN, Double.NaN, (m = ID.matcher(link)).find() ? cell(Long.parseUnsignedLong(m.group(1), 16)) : null);
    }

    /** The middle of a cell of the S2 geometry (s2geometry.io): the first half of Google's number for a place is one near the place. */
    private static double[] cell(long id) {
        final int[][] order = {{0, 1, 3, 2}, {0, 2, 3, 1}, {3, 2, 0, 1}, {3, 1, 0, 2}};
        final int[] turn = {1, 0, 0, 3};
        int face = (int) (id >>> 61), way = face & 1, level = 30 - Long.numberOfTrailingZeros(id) / 2;
        if (face > 5) return null;
        double x = 0, y = 0, size = 1;
        for (int k = 0; k < level; k++) {
            int at = (int) (id >>> 59 - 2 * k) & 3, part = order[way][at];
            size /= 2;
            x += (part >> 1) * size;
            y += (part & 1) * size;
            way ^= turn[at];
        }
        double u = flat(x + size / 2), v = flat(y + size / 2);
        double[] p = new double[][]{{1, u, v}, {-u, 1, v}, {-u, -v, 1}, {-1, -v, -u}, {v, -1, -u}, {v, u, -1}}[face];
        return new double[]{Math.toDegrees(Math.atan2(p[2], Math.hypot(p[0], p[1]))), Math.toDegrees(Math.atan2(p[1], p[0]))};
    }

    private static double flat(double s) { return s >= 0.5 ? (4 * s * s - 1) / 3 : (1 - 4 * (1 - s) * (1 - s)) / 3; }

    /** Latitude and longitude, as Google Maps copies or shows them: 37.81, -122.47 or 37\u00b048'36.0"N 122\u00b028'12.0"W. Null: the text is something else */
    public static double[] point(String text) {
        double a, b;
        Matcher m = DEGREES.matcher(text);
        if (m.find()) {
            a = Double.parseDouble(m.group(1)) * (m.group(2).equals("S") ? -1 : 1);
            b = Double.parseDouble(m.group(3)) * (m.group(4).equals("W") ? -1 : 1);
        } else if ((m = MINUTES.matcher(text)).find()) try {
            a = (Integer.parseInt(m.group(1)) + Integer.parseInt(m.group(2)) / 60.0 + Double.parseDouble(m.group(3)) / 3600) * (m.group(4).equals("S") ? -1 : 1);
            b = (Integer.parseInt(m.group(5)) + Integer.parseInt(m.group(6)) / 60.0 + Double.parseDouble(m.group(7)) / 3600) * (m.group(8).equals("W") ? -1 : 1);
        } catch (NumberFormatException e) { return null; } else return null;
        return Math.abs(a) <= 85 && Math.abs(b) <= 180 ? new double[]{a, b} : null;
    }

    /** Follows a link. Not on the main thread. */
    static GoogleLink open(String link) throws IOException {
        GoogleLink found = null;
        String at = link.replaceFirst("^http:", "https:");
        for (int i = 0; i < 6; i++) {
            GoogleLink now = read(at);
            if (now != null) found = now;
            if (found != null && found.known()) return found;
            if (in(at) == null && !at.startsWith("https://consent.google.")) break; // to nobody else
            HttpURLConnection c = (HttpURLConnection) new URL(at).openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                String next = c.getResponseCode() / 100 == 3 ? c.getHeaderField("Location") : null;
                if (next != null) { at = new URL(new URL(at), next).toString().replaceFirst("^http:", "https:"); continue; }
                break; // the page itself does not help: the position in it may be that of the reader
            } finally { c.disconnect(); }
        }
        return found;
    }

    private static double[] pair(Matcher m, boolean swapped) {
        double a = Double.parseDouble(m.group(1)), b = Double.parseDouble(m.group(2));
        return swapped ? new double[]{b, a} : new double[]{a, b};
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s, "UTF-8").trim(); } catch (Exception e) { return s; }
    }

    @Override public String toString() { return String.format(Locale.US, "%s %.6f %.6f", name, lat, lon); }
}
