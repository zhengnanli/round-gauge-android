package dev.roundgauge.map;

/** The colors of the map and of the panels on it. Vice, Night and Day look like the styles of the gauge (its main/map.c). */
final class Theme {
    static final Theme[] ALL = {
        new Theme("Vice", false, "1d0b3a 241046 0e4a50 26104a 321659 0e5a5c 12a5b8 8a5cc0 ff9ad5 5a3a86 12052a", "5b2a86 7d3797 9b3fa8 c04ab4 e058b4 ffa04f ffc24f",
                "3a1866 7a2a8c ff6ac8", "3cffff ffe3f6 ffffff ffd76a b16512 205bf7", "1a0b36 ffffff cdb9e8 ff3fa4 3a1866 d93a92 ff7a50"),
        new Theme("Night", false, "10161f 141c26 17331f 151d28 1c2735 17402a 1a5f9e 4a6078 8aa4c0 3a4654 080c12", "2c3a4a 3a4b5f 4a5f78 5f7894 7890b0 d99a45 ffb040",
                "1e2a38 2c3d52 5a7898", "00ffff dbe7f5 ffffff ffd48a a053fd a9531e", "141c28 ffffff a9bace 2f80ed 26364a 2563c8 3b9ae8"),
        new Theme("Day", true, "f1efe8 ebe8d8 c3dfb0 e9e5dc e6dccf bfe0ac 8cc8ea a89cc0 8a78a8 b5b0a8 bdb6aa", "ffffff ffffff ffffff fff3c0 ffe48c ffc46a ff9f4a",
                "dcd5c9 cfc6b8 b8ac9c", "0000c8 3a3a3a 303030 553a2a d06217 2d87c3", "ffffff 1d2430 5b6678 1766ff e6ebf4 1766ff 27a0ff"),
        new Theme("Sunset", false, "2b1226 33172a 3a3324 361730 43203a 4a4028 7a3b6e b0607a ffb08a 6e3a50 190914", "6a2f4a 8a3b50 a84a52 c95c50 e8764c ff9a48 ffc861",
                "4a1e3c 8c3a4c ff8a5a", "00ffff ffe6d6 ffffff ffd08a 534ef5 718516", "26101f ffffff e6bfc4 ff6b4a 4a2036 c93a5c ff8a3c"),
        new Theme("Forest", false, "0f1f18 14271d 1d4429 15291f 1f382b 23552f 2b7f86 5f8a6a b8d8a0 3c5a48 07110c", "2c4a3a 3a5f48 4c7a58 6a9a62 94b866 d8b850 f4d35e",
                "1f3a2c 33604a 8ac08a", "ffa5ff e2f4e0 ffffff f4e2a0 b75f2c 534ef5", "10241b ffffff b4d2be 3fae6a 24483a 2a8a58 8ab840"),
        new Theme("Ocean", false, "0a1c2e 0e2438 12403f 0f2740 173552 14504a 1583b0 4a86b0 8ad4f0 2f5575 04101c", "1f4a6c 296088 3678a0 4694b8 62b4d0 ffb454 ffd166",
                "143a5a 22648c 7ad8f0", "78ffff dcf2ff ffffff ffe0a0 b16512 7142ee", "0b2238 ffffff a8cbe2 14a3c7 1b4666 0f7fb0 2cc4c0"),
        new Theme("Paper", true, "f3e8d2 eee0c4 cdd0a0 ecdfc6 e6d3b4 c4cb98 a3bfb8 a08868 7a5c3c b09a7c a89070", "fbf5e6 fbf5e6 f6e6c0 efd09a e4b478 d08c50 b8643a",
                "e0cda8 cdb58c a88c64", "0000c8 4a3420 3c2a1a 6a2c14 3c87e1 718516", "fbf4e4 3c2a1a 806848 b8643a e8d8b8 a34a2a cf8a44"),
        new Theme("Mono", false, "121212 171717 1d211d 181818 222222 1f251f 2f363c 5a5a5a a8a8a8 3a3a3a 000000", "333333 444444 585858 707070 909090 b8b8b8 e4e4e4",
                "242424 3a3a3a 8a8a8a", "ffff00 e8e8e8 ffffff ffffff d50b93 49e9f8", "181818 ffffff b0b0b0 ffd400 303030 505050 8a8a8a"),
        // After the themes of code editors
        new Theme("Catppuccin Mocha", false, "1e1e2e 212333 26352f 232334 292a3c 2b4038 3a5f8f 6c7086 a6adc8 45475a 11111b", "3a3c50 4d5068 6a6e8c 8a84b8 b095dc fab387 f9e2af",
                "2a2b3d 45475a cba6f7", "5ae1ff cdd6f4 ffffff f5c2e7 d06217 a839de", "181825 cdd6f4 a6adc8 cba6f7 313244 8839ef d2588f"),
        new Theme("Catppuccin Latte", true, "eff1f5 e9ebe6 c5dfc0 e6e9ef dce0e8 c2e0bb 8fb8f5 9ca0b0 7c7f93 acb0be b4b8c6", "ffffff ffffff ffffff f6e2b8 f3cb85 f5a66a f07c3a",
                "dce0e8 ccd0da acb0be", "4b00d2 4c4f69 3c3f58 5a2ea6 b4065f b6770b", "ffffff 4c4f69 6c6f85 8839ef dfe3eb 7a2fe0 d85fb5"),
        new Theme("Dracula", false, "282a36 2b2e3b 263f3a 2d2f3d 343746 28493f 3d6a9c 6272a4 bd93f9 44475a 191a21", "3f4254 52566e 6272a4 8f7fd0 bd93f9 ffb86c f1fa8c",
                "343746 44475a bd93f9", "4bf0ff f8f8f2 ffffff ff79c6 b16512 b40fff", "21222c f8f8f2 b6bbd6 ff79c6 44475a 7d4fd0 e0559f"),
        new Theme("Nord", false, "2e3440 313844 36483f 333a47 3b4252 3b5046 5e81ac 7b88a1 d8dee9 4c566a 20242d", "434c5e 566178 6c7a94 81a1c1 88c0d0 d08770 ebcb8b",
                "3b4252 4c566a 88c0d0", "ffff00 e5e9f0 ffffff ebcb8b c4a4fe ed1c80", "272c36 eceff4 b8c2d4 88c0d0 3b4252 4a6d9a 8a6a9c"),
        new Theme("Gruvbox Dark", false, "282828 2c2b28 34391f 302e2c 3c3836 3b4224 458588 7c6f64 d5c4a1 504945 1d2021", "45403b 5a524b 7c6f64 a89984 d3a04f fe8019 fabd2f",
                "3c3836 504945 d79921", "00ffff ebdbb2 fbf1c7 fabd2f 7b50fc a5a5ff", "1d2021 fbf1c7 bdae93 fabd2f 3c3836 a8483a d0751f"),
        new Theme("Gruvbox Light", true, "f2e5bc eee0b4 d3d6a0 ebdbb2 e3d3a8 cdd396 9cc0b8 a89984 7c6f64 bdae93 b5a582", "fbf1c7 fbf1c7 fdf6d8 f4d68a e9b84c dd8a3a d65d0e",
                "dfcfa5 d5c4a1 bdae93", "0000d2 3c3836 3c3836 9d0006 2d87d2 548c03", "fbf1c7 3c3836 7c6f64 af3a03 ebdbb2 af3a03 c98a18"),
        new Theme("Tokyo Night", false, "1a1b26 1c1f2b 1d332f 1f2130 24283b 21403a 2f5d9e 565f89 a9b1d6 414868 0f0f16", "2c3148 3d4466 565f89 6f7fc0 7aa2f7 ff9e64 e0af68",
                "24283b 343a55 7aa2f7", "00ffff c0caf5 ffffff bb9af7 b16512 c256f9", "16161e c0caf5 9aa5ce 7aa2f7 292e42 3d59a1 9d6fe0"),
        new Theme("Solarized Dark", false, "002b36 032f39 0d3f30 073642 0d3f4b 154a33 1f6fa8 586e75 93a1a1 3f5a62 001a21", "17454f 2c5a64 586e75 7b8d8f a39a5c cb6a2c e0a818",
                "073642 1b4a56 2aa198", "00ffff eee8d5 fdf6e3 b5c7c9 b478ff 00c3b4", "01222b fdf6e3 93a1a1 2aa198 0a4250 1f6fa8 2aa198"),
        new Theme("Solarized Light", true, "fdf6e3 f6efd6 dbe2b4 eee8d5 e6dfc8 d3dfa8 8fc3e6 93a1a1 657b83 b9b8a6 c3bca4", "ffffff ffffff ffffff f3dfa0 e6c04c dc8240 cb4b16",
                "e6dfc8 d9d2ba b5b09a", "0000e1 586e75 073642 5b5fb0 3c87d2 467212", "fdf6e3 073642 657b83 268bd2 eee8d5 268bd2 2aa198"),
        new Theme("One Dark", false, "282c34 2a2f37 2b3d35 2d323b 343a44 2f463a 3a6fa3 5c6370 abb2bf 4b5263 181a1f", "3b414d 4e5666 687182 7f9cc4 61afef d19a66 e5c07b",
                "343a44 4b5263 61afef", "4bffff d7dae0 ffffff e5c07b c31eff b75f2c", "21252b e6e9ef abb2bf 61afef 3a404c 3b78c4 a855c4"),
        new Theme("Monokai", false, "272822 2a2c24 2f3d22 2d2e27 36372e 37481f 2f7f94 75715e cfcfc2 4e4d42 171812", "3e3d32 56554a 75715e a39a6a c9b85c fd971f e6db74",
                "36372e 4e4d42 a6e22e", "00e1ff f8f8f2 ffffff a6e22e 9696f0 7b50fc", "1e1f1a f8f8f2 cfcfc2 a6e22e 3e3d32 c01f5a e07c14"),
    };

    final String name;
    final boolean light;
    final String ground, farm, wood, town, campus, park, water, state, country, rail, rim; // of the map, #rrggbb
    final String[] roads, houses;                                                          // service to motorway; low to high
    final String route, street, place, city;                                               // the line, and the names
    final String[] others;                                                                 // the routes that were not chosen: unlike the roads, the route and each other, also for the color-blind
    final int panel, ink, soft, accent, chip, from, to;                                    // of the panels; from, to: the buttons
    final int onAccent;

    private Theme(String name, boolean light, String map, String roads, String houses, String lines, String panels) {
        this.name = name;
        this.light = light;
        String[] m = hex(map), l = hex(lines), p = panels.split(" ");
        ground = m[0]; farm = m[1]; wood = m[2]; town = m[3]; campus = m[4]; park = m[5]; water = m[6]; state = m[7]; country = m[8]; rail = m[9]; rim = m[10];
        this.roads = hex(roads);
        this.houses = hex(houses);
        route = l[0]; street = l[1]; place = l[2]; city = l[3];
        others = new String[]{l[4], l[5]};
        panel = color(p[0], 0xF2); ink = color(p[1], 255); soft = color(p[2], 255); accent = color(p[3], 255); chip = color(p[4], 0xF0); from = color(p[5], 255); to = color(p[6], 255);
        onAccent = bright(accent) > 0.35 ? 0xFF000000 : 0xFFFFFFFF;
    }

    static int between(int a, int b) { return ((a >> 1) & 0x7F7F7F7F) + ((b >> 1) & 0x7F7F7F7F) | 0xFF000000; }

    /** 0 to 1, as the eye sees it */
    static double bright(int color) {
        double all = 0;
        double[] part = {0.2126, 0.7152, 0.0722};
        for (int i = 0; i < 3; i++) {
            double c = (color >> 16 - 8 * i & 255) / 255.0;
            all += part[i] * (c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
        return all;
    }

    /** This theme by day or by night: its light or dark twin, else Day or Night */
    Theme at(boolean day) {
        if (light == day) return this;
        for (Theme t : ALL) if (t.light == day && t.name.contains(" ") && name.contains(" ") && t.name.split(" ")[0].equals(name.split(" ")[0])) return t;
        return named(day ? "Day" : "Night");
    }

    static Theme named(String name) {
        for (Theme t : ALL) if (t.name.equals(name)) return t;
        return ALL[0];
    }

    /** The colors for the map of the gauge (MAP_COLORS in its main/map.h) */
    byte[] forGauge() {
        String white = "#ffffff", accent = String.format("#%06x", this.accent & 0xFFFFFF);
        String[] all = {ground, rim, light ? accent : white, light ? white : accent, roads[6], light ? rim : roads[0], route,
                park, water, houses[0], water, rail, roads[0], roads[1], roads[2], roads[3], roads[4], roads[5], roads[5], roads[6]};
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (String c : all) for (int i = 1; i < 7; i += 2) out.write(Integer.parseInt(c.substring(i, i + 2), 16));
        out.write(light ? 1 : 0);
        return out.toByteArray();
    }

    int color(String hash) { return color(hash.substring(1), 255); }
    /** Around the names */
    String halo() { return light ? "#ffffff" : rim; }

    private static int color(String s, int alpha) { return alpha << 24 | Integer.parseInt(s, 16); }
    private static String[] hex(String s) {
        String[] all = s.split(" ");
        for (int i = 0; i < all.length; i++) all[i] = "#" + all[i];
        return all;
    }
}
