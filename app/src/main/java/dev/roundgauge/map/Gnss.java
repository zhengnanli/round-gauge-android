package dev.roundgauge.map;

import java.util.Locale;

/** The signals of the satellites, and what the receiver writes about its position. Plain Java, for test/GnssTest.java. */
final class Gnss {
    private Gnss() { }

    static final int GPS = 1, SBAS = 2, GLONASS = 3, QZSS = 4, BEIDOU = 5, GALILEO = 6, NAVIC = 7; // as in GnssStatus of Android
    static final int[] ORDER = {GPS, GALILEO, GLONASS, BEIDOU, QZSS, NAVIC, SBAS, 0};

    /** A satellite that sends on two bands has two of them. strength: dB-Hz, 0: none is heard. mhz 0: not known */
    record Signal(int system, int id, double strength, double elevation, double azimuth, double mhz, boolean almanac, boolean ephemeris, boolean used) {
        /** The letter is that of the RINEX files */
        String name() { return "?GSRJCEI".charAt(system < 1 || system > NAVIC ? 0 : system) + "" + id; }
        String band() { return Gnss.band(system, mhz); }
        /** Without the orbit both angles are 0 */
        boolean placed() { return elevation != 0 || azimuth != 0; }
    }

    static String system(int system) {
        return switch (system) {
            case GPS -> "GPS";
            case SBAS -> "SBAS";
            case GLONASS -> "GLONASS";
            case QZSS -> "QZSS";
            case BEIDOU -> "BeiDou";
            case GALILEO -> "Galileo";
            case NAVIC -> "NavIC";
            default -> "Others";
        };
    }

    /** The name of the frequency in this system. A frequency without a name: its MHz */
    static String band(int system, double mhz) {
        if (mhz <= 0) return "";
        // Each GLONASS satellite has a frequency of its own in these two bands
        if (system == GLONASS && mhz > 1597.5 && mhz < 1606) return "L1";
        if (system == GLONASS && mhz > 1242 && mhz < 1249.5) return "L2";
        Object[] all = switch (system) {
            case GPS, SBAS -> new Object[]{1575.42, "L1", 1227.6, "L2", 1176.45, "L5"};
            case QZSS -> new Object[]{1575.42, "L1", 1227.6, "L2", 1176.45, "L5", 1278.75, "L6"};
            case GLONASS -> new Object[]{1202.025, "L3"};
            case GALILEO -> new Object[]{1575.42, "E1", 1176.45, "E5a", 1207.14, "E5b", 1191.795, "E5", 1278.75, "E6"};
            case BEIDOU -> new Object[]{1561.098, "B1I", 1575.42, "B1C", 1176.45, "B2a", 1207.14, "B2b", 1268.52, "B3I"};
            case NAVIC -> new Object[]{1575.42, "L1", 1176.45, "L5", 2492.028, "S"};
            default -> new Object[0];
        };
        for (int i = 0; i < all.length; i += 2) if (Math.abs((double) all[i] - mhz) < 1) return (String) all[i + 1];
        return Math.round(mhz) + "";
    }

    /** What the receiver writes as text (NMEA 0183), and Android does not give in another way. NaN and 0: not known */
    static final class Nmea {
        double pdop = Double.NaN, hdop = Double.NaN, vdop = Double.NaN; // how much the places of the satellites spread the error
        double seaLevel = Double.NaN; // the height above the sea, m
        int dimensions, quality;

        /** Without a position all of it is old */
        void clear() { pdop = hdop = vdop = seaLevel = Double.NaN; dimensions = quality = 0; }

        void read(String line) {
            int end = line.indexOf('*');
            if (end < 7 || line.length() < end + 3 || line.charAt(0) != '$') return;
            int sum = 0;
            for (int i = 1; i < end; i++) sum ^= line.charAt(i);
            if (!String.format(Locale.US, "%02X", sum).equalsIgnoreCase(line.substring(end + 1, end + 3))) return;
            String[] f = line.substring(0, end).split(",", -1);
            if (f[0].endsWith("GSA") && f.length > 17) {
                double p = number(f[15]), h = number(f[16]), v = number(f[17]);
                if (!(p < 50)) return; // no position: empty, or 99.99
                pdop = p;
                hdop = h;
                vdop = v;
                dimensions = (int) number(f[2]);
            } else if (f[0].endsWith("GGA") && f.length > 9) {
                quality = (int) number(f[6]);
                seaLevel = quality > 0 ? number(f[9]) : Double.NaN;
            }
        }

        private static double number(String s) { try { return Double.parseDouble(s); } catch (NumberFormatException e) { return Double.NaN; } }

        String kind() {
            String d = dimensions == 2 ? "2D" : "3D";
            return switch (quality) {
                case 2 -> d + ", with corrections";
                case 4, 5 -> d + ", RTK";
                case 6 -> "Estimated";
                default -> d;
            };
        }
    }

    // The texts of the page

    static String meters(double m, boolean miles) { return miles ? String.format(Locale.US, "%,.0f ft", m / 0.3048) : String.format(Locale.US, "%,.1f m", m); }
    /** The accuracy on the map, for a short look. Without a new position for 10 seconds (age, in ms) the old one says nothing */
    static String shortly(double accuracy, long age, boolean miles) { return accuracy < 0 || age >= 10000 ? "No GPS" : String.format(Locale.US, miles ? "GPS \u00b1 %.0f ft" : "GPS \u00b1 %.0f m", miles ? accuracy / 0.3048 : accuracy); }
    static String speed(double v, boolean miles) { return miles ? String.format(Locale.US, "%.1f mph", v * 2.236936) : String.format(Locale.US, "%.1f km/h", v * 3.6); }

    static String direction(double bearing) {
        String[] names = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return Math.round(bearing) % 360 + "\u00b0 " + names[(int) Math.round(((bearing % 360) + 360) % 360 / 45) % 8];
    }

    static String coordinate(double v, String plus, String minus) { return String.format(Locale.US, "%.6f\u00b0 ", Math.abs(v)) + (v < 0 ? minus : plus); }
}
