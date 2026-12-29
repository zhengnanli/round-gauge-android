package dev.roundgauge.map;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** What a driver may mean with the words of a search, and which place fits best. Plain Java, tested in test/QueryTest.java. */
public final class Query {
    private static final int MOST = 12; // spellings
    private static final Map<String, String[]> ALSO = new HashMap<>(), KINDS = new HashMap<>();
    private static final Map<String, String> SHORT = new HashMap<>();
    private static final String STATES = "a[klrz]|c[aot]|d[ce]|fl|ga|hi|i[adln]|k[sy]|la|m[adeinost]|n[cdehjmvy]|o[hkr]|pa|ri|s[cd]|t[nx]|ut|v[at]|w[aivy]|"
            + "alabama|alaska|arizona|arkansas|california|colorado|connecticut|delaware|florida|georgia|hawaii|idaho|illinois|indiana|iowa|kansas|kentucky|louisiana|maine|"
            + "maryland|massachusetts|michigan|minnesota|mississippi|missouri|montana|nebraska|nevada|new hampshire|new jersey|new mexico|new york|north carolina|north dakota|"
            + "ohio|oklahoma|oregon|pennsylvania|rhode island|south carolina|south dakota|tennessee|texas|utah|vermont|west virginia|virginia|washington|wisconsin|wyoming";
    private static final Set<String> IDLE = Set.of("the", "near", "nearby", "nearest", "closest", "me", "a", "an", "to", "in", "at", "around", "here");
    static {
        for (String s : ("st=street,saint rd=road ave=avenue av=avenue blvd=boulevard dr=drive ln=lane ct=court cir=circle pkwy=parkway hwy=highway pl=place sq=square "
                + "trl=trail ter=terrace expy=expressway n=north s=south e=east w=west ne=northeast nw=northwest se=southeast sw=southwest mt=mount ft=fort "
                + "center=centre theater=theatre").split(" ")) {
            String a = s.substring(0, s.indexOf('=')), b = s.substring(s.indexOf('=') + 1);
            ALSO.put(a, b.split(","));
            for (String one : b.split(",")) SHORT.put(one, a);
            for (String one : b.split(",")) ALSO.merge(one, new String[]{a}, (x, y) -> { String[] z = Arrays.copyOf(x, x.length + 1); z[x.length] = y[0]; return z; });
        }
        for (String s : ("coffee,coffee shop,cafe=Cafe;food,eat,restaurant,lunch,dinner=Restaurant,Fast food,Food court;gas,gas station,fuel,petrol=Gas station;"
                + "ev,ev charger,ev charging,charger,charging,charging station,car charger=Charging station;grocery,groceries,grocery store,supermarket=Supermarket;"
                + "store,shopping=Supermarket,Mall,Convenience store;pharmacy,drugstore,drug store,chemist=Pharmacy;hotel,motel,lodging=Hotel,Motel;bank=Bank;atm,cash=ATM;"
                + "hospital,emergency room=Hospital;doctor,clinic,urgent care=Doctor,Clinic;mechanic,car repair,auto repair=Car repair;movie,cinema,movie theater=Cinema;"
                + "church=Place of worship;airport=Airport;police,police station=Police;parking,parking lot=Parking;school=School;park=Park;bar,pub=Bar;museum=Museum;"
                + "library=Library;post office=Post office;car wash=Car wash;mall=Mall;fire station=Fire station").split(";"))
            for (String word : s.substring(0, s.indexOf('=')).split(",")) KINDS.put(word, s.substring(s.indexOf('=') + 1).split(","));
    }

    /** For MATCH of the table words: a place fits when it fits one of them */
    public final List<String> matches = new ArrayList<>();
    private final String plain;
    private final List<String> kinds;
    List<String> kinds() { return kinds; }
    final boolean number; // starts with the number of a house
    public final List<String> words;

    public Query(String text) {
        words = split(text);
        List<String> useful = new ArrayList<>(words);
        useful.removeIf(w -> IDLE.contains(w));
        // "chick fil a", "in n out": words that look idle belong to a name; then only "near me" and the like go
        boolean near = words.contains("near") || words.contains("nearby") || words.contains("nearest") || words.contains("closest");
        List<String> all = near && !useful.isEmpty() ? useful : words;
        plain = joined(all);
        String phrase = String.join(" ", useful), one = phrase.endsWith("s") && !phrase.endsWith("ss") ? phrase.substring(0, phrase.length() - 1) : phrase;
        kinds = List.of(KINDS.getOrDefault(phrase, KINDS.getOrDefault(one, new String[0])));
        number = !all.isEmpty() && all.get(0).matches("\\d+[a-z]?");

        List<String> some = new ArrayList<>(List.of(""));
        for (int i = 0; i < all.size(); i++) {
            String w = all.get(i);
            Set<String> forms = new LinkedHashSet<>();
            forms.add(form(w, i == all.size() - 1));
            for (String other : ALSO.getOrDefault(w, new String[0])) forms.add(other);
            List<String> next = new ArrayList<>();
            for (String f : forms) for (String s : some) if (next.size() < MOST) next.add(s.isEmpty() ? f : s + " " + f);
            some = next;
        }
        Set<String> once = new LinkedHashSet<>(some);
        once.remove("");
        if (all.size() == 2 && all.get(0).length() > 1 && !number) once.add(all.get(0) + all.get(1) + "*"); // wal-mart
        for (String k : kinds) {
            StringBuilder s = new StringBuilder();
            for (String w : split(k)) s.append(s.length() == 0 ? "" : " ").append("detail:").append(w);
            once.add(s.toString());
        }
        matches.addAll(once);
    }

    /** One string to compare: "The Main Street" and "main st" are the same */
    private static String joined(List<String> words) {
        StringBuilder s = new StringBuilder();
        for (String w : words) if (!w.equals("the")) s.append(SHORT.getOrDefault(w, w));
        return s.toString();
    }

    /** All words are in the name, not only in the town: "home depot" is no depot in Homewood */
    private boolean named(List<String> name, String joined) {
        for (String w : words) {
            if (IDLE.contains(w)) continue;
            String stem = w.length() > 3 && w.endsWith("s") ? w.substring(0, w.length() - 1) : w, brief = SHORT.getOrDefault(w, w);
            boolean here = joined.startsWith(plain);
            for (String n : name) here |= n.startsWith(stem) || SHORT.getOrDefault(n, n).equals(brief);
            if (!here) return false;
        }
        return true;
    }

    private static String form(String w, boolean last) {
        if (w.length() == 1 || w.matches("\\d+") && !last) return w; // the start of too many words
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss")) w = w.substring(0, w.length() - 1); // McDonald's, restaurants
        return w + "*";
    }

    /** As the search file splits them, but the 's of a name goes */
    static List<String> split(String text) {
        List<String> all = new ArrayList<>();
        // GoldenGateNoodleBBQ is Golden Gate Noodle BBQ, but McDonald's and AutoZone stay one word (spaced() in tools/make_places.py)
        StringBuilder spaced = new StringBuilder();
        for (String w : text.split("\\s+")) spaced.append(w.split("(?<=[a-z])(?=[A-Z])").length > 2 ? w.replaceAll("(?<=[a-z])(?=[A-Z])", " ") : w).append(' ');
        for (String w : fold(spaced.toString()).replaceAll("['\u2019\u2018`]s\\b", "s").replaceAll("['\u2019\u2018`]", " ").split("[^\\p{L}\\p{N}]+")) if (!w.isEmpty()) all.add(w);
        return all;
    }

    private static String fold(String s) { return java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", ""); }

    /** Smaller is better: the distance, and more for a poor fit. */
    public double score(String name, String kind, double meters) {
        List<String> parts = split(name);
        String n = joined(parts);
        boolean town = kind.equals("City") || kind.equals("Town");
        if (town && n.equals(plain)) return kind.equals("City") ? 0 : meters / 1e4;
        double factor;
        if (kind.equals("Address")) factor = number ? n.startsWith(plain) ? 0.5 : 1 : 30;
        else if (n.equals(plain) || n.equals(plain + "s") || plain.equals(n + "s")) factor = kinds.isEmpty() ? 0.5 : 1;
        else if (kinds.contains(kind)) factor = kinds.indexOf(kind) == 0 ? 1 : 1.3;
        else if (n.startsWith(plain) && plain.length() > 2) factor = kinds.isEmpty() ? 1 : 3;
        else if (kind.equals("Street")) factor = 4;
        else factor = kinds.isEmpty() ? 2 : 4;
        if (kind.equals("Street") && !number) factor *= 2;
        if (kinds.isEmpty() && !kind.equals("Address") && !named(parts, n)) factor *= 3;
        if (kind.equals("Parking") && !kinds.contains("Parking")) factor *= 4; // the lot of the store
        return (meters + 500) * factor;
    }

    /** The same search without "in", the state and the postal code, which the search file does not have: "golden gate in springfield, il 62704". Null: it has none */
    public String shorter() {
        String all = String.join(" ", words), s = all.replaceFirst(" (usa|us|united states)$", "").replaceFirst("(?<=\\D) \\d{5}( \\d{4})?$", "").replaceFirst(" (" + STATES + ")$", "");
        List<String> useful = new ArrayList<>(split(s));
        useful.removeIf(IDLE::contains);
        s = String.join(" ", useful);
        return s.isEmpty() || s.equals(all) ? null : s;
    }

    /** The same search with a word spelled another way */
    String with(int word, String other) {
        List<String> all = new ArrayList<>(words);
        all.set(word, other);
        return String.join(" ", all);
    }

    /** Faults between what was typed and a word, or the start of a word; 9: too many. Two letters in the wrong order are one fault. */
    public static int faults(String typed, String word) {
        int a = typed.length(), b = Math.min(word.length(), a + 2), most = a < 4 ? 0 : a < 8 ? 1 : 2;
        if (most == 0 || word.length() < a - most) return 9;
        int[][] d = new int[a + 1][b + 1];
        for (int i = 0; i <= a; i++) d[i][0] = i;
        for (int j = 0; j <= b; j++) d[0][j] = j;
        for (int i = 1; i <= a; i++)
            for (int j = 1; j <= b; j++) {
                int v = Math.min(Math.min(d[i - 1][j], d[i][j - 1]) + 1, d[i - 1][j - 1] + (typed.charAt(i - 1) == word.charAt(j - 1) ? 0 : 1));
                if (i > 1 && j > 1 && typed.charAt(i - 1) == word.charAt(j - 2) && typed.charAt(i - 2) == word.charAt(j - 1)) v = Math.min(v, d[i - 2][j - 2] + 1);
                d[i][j] = v;
            }
        int best = 9;
        for (int j = Math.max(1, a - most); j <= b; j++) best = Math.min(best, d[a][j]);
        return best <= most ? best : 9;
    }
}
