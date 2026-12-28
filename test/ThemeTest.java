package dev.roundgauge.map;

/** All colors of a theme are there, and its texts can be read. */
public final class ThemeTest {
    private static void check(boolean yes, String what) { if (!yes) { System.err.println("failed: " + what); System.exit(1); } }
    private static double contrast(int a, int b) { double x = Theme.bright(a), y = Theme.bright(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); }

    public static void main(String[] none) {
        for (Theme t : Theme.ALL) {
            check(t.roads.length == 7 && t.houses.length == 3 && t.forGauge().length == 61, t.name + ": number of colors");
            check(contrast(t.ink, t.panel) > 6 && contrast(t.soft, t.panel) > 4, t.name + ": text " + contrast(t.ink, t.panel) + ", " + contrast(t.soft, t.panel));
            check(contrast(t.onAccent, t.accent) > 2.8, t.name + ": text on the accent " + contrast(t.onAccent, t.accent));
            check(contrast(t.color(t.route), t.color(t.ground)) > 3, t.name + ": route " + contrast(t.color(t.route), t.color(t.ground)));
            check(contrast(0xFFFFFFFF, t.from) > 3 && contrast(0xFFFFFFFF, t.to) > 2.1, t.name + ": white on the buttons " + contrast(0xFFFFFFFF, t.from) + ", " + contrast(0xFFFFFFFF, t.to));
            check(Theme.named(t.name) == t && t.at(t.light) == t && t.at(!t.light).light != t.light, t.name + ": twin");
        }
        check(Theme.named("Catppuccin Mocha").at(true).name.equals("Catppuccin Latte") && Theme.named("Dracula").at(true).name.equals("Day"), "twins");
        System.out.println("themes: all checks passed");
    }
}
