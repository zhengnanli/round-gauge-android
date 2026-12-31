package dev.roundgauge.map;

/** The page "GPS", without a phone */
public class GnssTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    /** With its check sum */
    private static String line(String s) {
        int sum = 0;
        for (char c : s.toCharArray()) sum ^= c;
        return "$" + s + String.format("*%02X\r\n", sum);
    }

    public static void main(String[] a) {
        String[][] bands = {{"1", "1575.42", "L1"}, {"1", "1176.45", "L5"}, {"6", "1575.42", "E1"}, {"6", "1176.45", "E5a"}, {"6", "1207.14", "E5b"}, {"5", "1561.098", "B1I"}, {"5", "1575.42", "B1C"},
                {"5", "1176.45", "B2a"}, {"3", "1598.0625", "L1"}, {"3", "1605.375", "L1"}, {"3", "1242.9375", "L2"}, {"3", "1248.625", "L2"}, {"7", "2492.028", "S"}, {"2", "1575.42", "L1"}, {"1", "0", ""}, {"1", "1300.4", "1300"}};
        for (String[] b : bands) check(Gnss.band(Integer.parseInt(b[0]), (float) (Double.parseDouble(b[1]) * 1e6) / 1e6).equals(b[2]), String.join(" ", b)); // Android gives the frequency as a float
        String names = "";
        for (int s = 0; s < 9; s++) names += new Gnss.Signal(s, 7, 30, 1, 1, 0, true, true, true).name() + " ";
        check(names.equals("?7 G7 S7 R7 J7 C7 E7 I7 ?7 "), names);

        Gnss.Nmea n = new Gnss.Nmea();
        n.read("$GPGSA,A,3,04,05,,09,12,,,24,,,,,2.5,1.3,2.1*39\r\n"); // the example in the descriptions of NMEA
        check(n.pdop == 2.5 && n.hdop == 1.3 && n.vdop == 2.1 && n.dimensions == 3, "GSA");
        n.read("$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47");
        check(n.seaLevel == 545.4 && n.quality == 1 && n.kind().equals("3D"), "GGA");
        n.read("$GPGSA,A,3,04,05,,09,12,,,24,,,,,9.5,1.3,2.1*39\r\n");
        check(n.pdop == 2.5, "a damaged line");
        n.read(line("GNGSA,A,1,,,,,,,,,,,,,99.99,99.99,99.99,1"));
        n.read(line("GNGSA,A,1,,,,,,,,,,,,,,,,4"));
        check(n.pdop == 2.5, "a system without a position");
        n.read(line("GNGSA,A,2,03,14,,,,,,,,,,,3.6,1.8,3.1,1"));
        n.read(line("GNGGA,172814.00,2803.208136,N,08225.981423,W,2,08,1.1,-19.7,M,-24.8,M,,"));
        check(n.vdop == 3.1 && n.seaLevel == -19.7 && n.kind().equals("2D, with corrections"), "the newer lines: " + n.kind());
        for (String s : new String[]{"", "$", "$*", "*", "$GPGSA*", "$GPGSA,A,3*", "GPGSA,1*00", line("GPGSA"), line("GPGGA,,,,,,,,,"), line("GPTXT,01,01")}) n.read(s);
        check(Double.isNaN(n.seaLevel), "no position");
        n.clear();
        check(Double.isNaN(n.pdop) && n.dimensions == 0, "clear");

        String t = Gnss.meters(100, true) + ", " + Gnss.meters(1234.56, false) + ", " + Gnss.speed(10, true) + ", " + Gnss.speed(10, false) + ", " + Gnss.coordinate(-122.4194, "E", "W") + ", " + Gnss.coordinate(37.7749, "N", "S");
        check(t.equals("328 ft, 1,234.6 m, 22.4 mph, 36.0 km/h, 122.419400\u00b0 W, 37.774900\u00b0 N"), t);
        String d = Gnss.direction(0) + " " + Gnss.direction(359.7) + " " + Gnss.direction(337) + " " + Gnss.direction(338) + " " + Gnss.direction(135);
        check(d.equals("0\u00b0 N 0\u00b0 N 337\u00b0 NW 338\u00b0 N 135\u00b0 SE"), d);
        String g = Gnss.shortly(4.7, 1000, false) + ", " + Gnss.shortly(4.7, 1000, true) + ", " + Gnss.shortly(4.7, 10000, true) + ", " + Gnss.shortly(-1, 0, true);
        check(g.equals("GPS \u00b1 5 m, GPS \u00b1 15 ft, No GPS, No GPS"), g);
        System.out.println("satellites: all checks passed");
    }
}
