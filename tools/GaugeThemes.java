package dev.roundgauge.map;

/** Writes the themes for the gauge, its main/themes.h: tools/gauge_themes.sh > ../round-gauge/main/themes.h */
final class GaugeThemes {
    public static void main(String[] args) {
        java.util.List<Theme> all = new java.util.ArrayList<>(java.util.List.of(Theme.named("Night"), Theme.named("Vice"), Theme.named("Day"))); // map_style_t of the gauge
        for (Theme t : Theme.ALL) if (!all.contains(t)) all.add(t);
        System.out.println("// Made by tools/gauge_themes.sh of the companion app from its Theme.java. The colors are in the order of map_colors_t.");
        for (Theme t : all) {
            byte[] c = t.forGauge();
            StringBuilder s = new StringBuilder("{\"" + t.name + "\", {");
            for (int i = 0; i + 2 < c.length; i += 3) s.append(i == 0 ? "" : ", ").append(String.format("RGB(0x%02x%02x%02x)", c[i], c[i + 1], c[i + 2]));
            System.out.println(s + "}},");
        }
    }
}
