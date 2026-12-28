import dev.roundgauge.map.Query;

/** Checks how a search is understood and which place comes first. tools/test.sh runs it. */
public class QueryTest {
    private static void check(boolean ok, String what) {
        if (ok) return;
        System.out.println("failed: " + what);
        System.exit(1);
    }

    /** The first place must come before the second. A place is: name, kind, meters */
    private static void first(String text, String a, String kindA, double metersA, String b, String kindB, double metersB) {
        Query q = new Query(text);
        check(q.score(a, kindA, metersA) < q.score(b, kindB, metersB), text + ": " + a + " before " + b);
    }

    public static void main(String[] args) {
        check(new Query("mcdonalds").matches.contains("mcdonald*") && new Query("McDonald\u2019s").matches.contains("mcdonald*"), "McDonald's");
        check(new Query("wal-mart").matches.contains("walmart*"), "Walmart in two words");
        check(new Query("main st").matches.contains("main* street"), "St is Street: " + new Query("main st").matches);
        check(new Query("chick fil a").matches.contains("chick* fil* a"), "chick fil a: " + new Query("chick fil a").matches);
        check(new Query("hospital near me").matches.contains("detail:hospital"), "hospital near me");
        check(new Query(" - ").matches.isEmpty() && new Query("").matches.isEmpty(), "no words");
        check(new Query("n s e w st rd ave blvd dr").matches.size() <= 14, "too many spellings");
        for (String s : new String[]{"Golden Gate in Springfield, IL", "golden gate springfield il 62704", "golden gate, Springfield, Illinois, USA"}) check("golden gate springfield".equals(new Query(s).shorter()), s + ": " + new Query(s).shorter());
        check(new Query("home depot").shorter() == null && new Query("california").shorter() == null && new Query("me").shorter() == null, "nothing to leave out");
        check(new Query("GoldenGateNoodleBBQ & HOTPOT").words.equals(java.util.List.of("golden", "gate", "noodle", "bbq", "hotpot")), "words without spaces");
        check(new Query("AutoZone").words.equals(java.util.List.of("autozone")) && new Query("McDonald's").words.equals(java.util.List.of("mcdonalds")), "one word");
        first("home depot", "The Home Depot", "Shop", 15000, "Bitcoin Depot", "ATM", 4000);
        first("airport", "City International", "Airport", 9000, "3021 Airport Highway", "Address", 1000);
        first("walmart", "Walmart Supercenter", "Supermarket", 6000, "Walmart Parking", "Parking", 5900);
        first("oakland", "Oakland", "City", 90000, "Oakland Grill", "Restaurant", 300);
        first("main st", "Main Street", "Street", 9000, "Main Stay Suites", "Hotel", 60000);
        first("12 main st", "12 Main Street", "Address", 9000, "Main Street", "Street", 9000);
        first("gas", "Shell", "Gas station", 1000, "Gas Light Grill", "Restaurant", 800);
        check(Query.faults("starbcks", "starbucks") == 1 && Query.faults("wafle", "waffle") == 1 && Query.faults("wlamart", "walmart") == 1, "typing faults");
        check(Query.faults("starbu", "starbucks") == 0 && Query.faults("gas", "gap") == 9 && Query.faults("hotel", "school") == 9, "no typing faults");
        System.out.println("search: all checks passed");
    }
}
