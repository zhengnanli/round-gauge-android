package dev.roundgauge.map;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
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
            BARE = Pattern.compile("^\\s*" + NUMBER + ",\\s*" + NUMBER + "\\s*$"), IMAGE = Pattern.compile("center=" + NUMBER + "%2C" + NUMBER);
    private static final Map<String, String> SHORT = Map.ofEntries(Map.entry("St", "Street"), Map.entry("Rd", "Road"), Map.entry("Ave", "Avenue"), Map.entry("Blvd", "Boulevard"),
            Map.entry("Dr", "Drive"), Map.entry("Ln", "Lane"), Map.entry("Ct", "Court"), Map.entry("Cir", "Circle"), Map.entry("Pkwy", "Parkway"), Map.entry("Hwy", "Highway"),
            Map.entry("Pl", "Place"), Map.entry("Sq", "Square"), Map.entry("N", "North"), Map.entry("S", "South"), Map.entry("E", "East"), Map.entry("W", "West"));

    public final String name;     // "" when the link has none
    public final double lat, lon; // NaN: only the name is known

    private GoogleLink(String name, double lat, double lon) { this.name = name; this.lat = lat; this.lon = lon; }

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
        if (at != null && Math.abs(at[0]) <= 85 && Math.abs(at[1]) <= 180) return new GoogleLink(name, at[0], at[1]);
        return name.isEmpty() ? null : new GoogleLink(name, Double.NaN, Double.NaN);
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
                if (c.getResponseCode() != 200) break;
                try (InputStream in = c.getInputStream()) { // the picture of the place names its middle
                    Matcher m = IMAGE.matcher(new String(in.readNBytes(400000), StandardCharsets.UTF_8));
                    if (m.find()) return new GoogleLink(found == null ? "" : found.name, Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)));
                }
                break;
            } finally { c.disconnect(); }
        }
        return found;
    }

    /** What to search for when only the name is known: the street and number, if there is one. */
    public String words() {
        for (String part : name.split(",")) {
            if (!part.trim().matches("\\d+\\w? .*")) continue;
            StringBuilder s = new StringBuilder();
            for (String w : part.trim().split("\\s+")) s.append(s.length() == 0 ? "" : " ").append(SHORT.getOrDefault(w.replace(".", ""), w));
            return s.toString();
        }
        return name.split(",")[0].trim();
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
