import dev.roundgauge.map.TileEncoder;
import java.nio.file.*;

/** EncodeTile x y in.pbf out.tile : what the phone sends for one map tile. */
public class EncodeTile {
    public static void main(String[] a) throws Exception {
        TileEncoder t = new TileEncoder(Integer.parseInt(a[0]), Integer.parseInt(a[1]), Files.readAllBytes(Path.of(a[2])));
        Files.write(Path.of(a[3]), t.bytes);
        System.out.println(a[3] + ": " + t.bytes.length + " bytes, " + t.roads.size() + " named roads");
    }
}
