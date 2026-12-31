package dev.roundgauge.map;

/** All colors of a theme are there, and its texts can be read. */
public final class ThemeTest {
    private static void check(boolean yes, String what) { if (!yes) { System.err.println("failed: " + what); System.exit(1); } }
    private static double contrast(int a, int b) { double x = Theme.bright(a), y = Theme.bright(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); }

    /** How different two colors look: 100 times the distance in OKLab (https://bottosson.github.io/posts/oklab) */
    private static double unlike(int a, int b) {
        double[] x = lab(a), y = lab(b);
        return 100 * Math.sqrt(Math.pow(x[0] - y[0], 2) + Math.pow(x[1] - y[1], 2) + Math.pow(x[2] - y[2], 2));
    }
    private static double[] lab(int color) {
        double[] c = new double[3];
        for (int i = 0; i < 3; i++) { double v = (color >> 16 - 8 * i & 255) / 255.0; c[i] = v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); }
        double l = Math.cbrt(0.4122214708 * c[0] + 0.5363325363 * c[1] + 0.0514459929 * c[2]), m = Math.cbrt(0.2119034982 * c[0] + 0.6806995451 * c[1] + 0.1073969566 * c[2]),
                s = Math.cbrt(0.0883024619 * c[0] + 0.2817188376 * c[1] + 0.6299787005 * c[2]);
        return new double[]{0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s, 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s, 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s};
    }

    public static void main(String[] none) {
        for (Theme t : Theme.ALL) {
            check(t.roads.length == 7 && t.houses.length == 3 && t.forGauge().length == 61, t.name + ": number of colors");
            check(contrast(t.ink, t.panel) > 6 && contrast(t.soft, t.panel) > 4, t.name + ": text " + contrast(t.ink, t.panel) + ", " + contrast(t.soft, t.panel));
            check(contrast(t.onAccent, t.accent) > 2.8, t.name + ": text on the accent " + contrast(t.onAccent, t.accent));
            check(contrast(t.color(t.route), t.color(t.ground)) > 8, t.name + ": route " + contrast(t.color(t.route), t.color(t.ground)));
            for (String road : t.roads) check(unlike(t.color(t.route), t.color(road)) > 15, t.name + ": route beside a road " + road + " " + unlike(t.color(t.route), t.color(road)));
            for (String other : t.others) check(unlike(t.color(t.route), t.color(other)) > 15 && contrast(t.color(t.route), t.color(t.ground)) > contrast(t.color(other), t.color(t.ground)), t.name + ": route beside another one " + other);
            check(contrast(0xFFFFFFFF, t.from) > 3 && contrast(0xFFFFFFFF, t.to) > 2.1, t.name + ": white on the buttons " + contrast(0xFFFFFFFF, t.from) + ", " + contrast(0xFFFFFFFF, t.to));
            check(Theme.named(t.name) == t && t.at(t.light) == t && t.at(!t.light).light != t.light, t.name + ": twin");
        }
        check(Theme.named("Catppuccin Mocha").at(true).name.equals("Catppuccin Latte") && Theme.named("Dracula").at(true).name.equals("Day"), "twins");
        System.out.println("themes: all checks passed");
    }
}
