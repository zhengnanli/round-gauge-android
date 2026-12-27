package dev.roundgauge.map;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The maps on the phone: files of tools/make_map.sh in the folder itself, and one folder more for each set that was
 * added later (tools/install_maps.sh, or the page "Offline maps" of the app).
 */
final class MapFiles {
    static final class Pack {
        final File folder;
        final boolean own; // not the main folder: may be deleted in the app
        final List<File> maps = new ArrayList<>();
        File routes, places; // null: not there
        long bytes;
        Pack(File folder, boolean own) { this.folder = folder; this.own = own; }

        String name() {
            if (own) try { return new String(Files.readAllBytes(new File(folder, "name.txt").toPath())).trim(); } catch (IOException e) { return folder.getName(); }
            StringBuilder s = new StringBuilder();
            for (File f : maps) s.append(s.length() == 0 ? "" : ", ").append(title(f.getName()));
            return s.toString();
        }
    }

    static volatile int version; // counts the changes
    final List<Pack> packs = new ArrayList<>();
    final List<File> maps = new ArrayList<>(), routes = new ArrayList<>(), places = new ArrayList<>();

    MapFiles(Context c) {
        File folder = folder(c);
        if (folder == null) return;
        read(folder, false);
        File[] more = folder.listFiles(f -> f.isDirectory() && !f.getName().endsWith(".part"));
        if (more == null) return;
        Arrays.sort(more);
        for (File f : more) read(f, true);
    }

    static File folder(Context c) { return c.getExternalFilesDir("maps"); }

    static String title(String file) {
        String s = file.replaceFirst("\\.pmtiles$", "").replace('-', ' ');
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + s.substring(1);
    }

    private void read(File folder, boolean own) {
        File[] all = folder.listFiles(File::isFile);
        if (all == null) return;
        Arrays.sort(all);
        Pack p = new Pack(folder, own);
        for (File f : all) {
            if (f.getName().endsWith(".pmtiles")) p.maps.add(f);
            else if (f.getName().equals("routes.tar")) p.routes = f;
            else if (f.getName().equals("places.db")) p.places = f;
            else continue;
            p.bytes += f.length();
        }
        if (p.bytes == 0) return;
        packs.add(p);
        maps.addAll(p.maps);
        if (p.routes != null) routes.add(p.routes);
        if (p.places != null) places.add(p.places);
    }

    static void delete(File folder) {
        File[] all = folder.listFiles();
        if (all != null) for (File f : all) f.delete();
        folder.delete();
    }
}
