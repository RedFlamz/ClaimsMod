package dev.claimsmap.fill;

import dev.claimsmap.MapIntegrations;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The filled areas of the active web map (stored per map host in fills/areas.json), shared by every map mod.
 * <p>
 * Changed on the client thread only. {@link #all()} returns an immutable snapshot, safe to read from any thread
 * (Xaero's map threads read it while building map textures).
 */
public final class FillAreas {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ClaimsMap-FillFiles");
        t.setDaemon(true);
        return t;
    });

    private static volatile List<FillStore.FillArea> snapshot; // null = not loaded for the current map
    private static volatile int generation;

    private FillAreas() {
    }

    /** All areas of the active map (newest last). */
    public static List<FillStore.FillArea> all() {
        List<FillStore.FillArea> s = snapshot;
        if (s == null) {
            s = List.copyOf(FillStore.loadAreas());
            snapshot = s;
        }
        return s;
    }

    /** Changes whenever the set of areas changes (used to invalidate caches built from them). */
    public static int generation() {
        return generation;
    }

    /** Areas containing block (x, z) in {@code dim}, newest first. */
    public static List<FillStore.FillArea> at(ResourceKey<Level> dim, int x, int z) {
        List<FillStore.FillArea> out = new ArrayList<>();
        String d = dim.identifier().toString();
        for (FillStore.FillArea a : all()) if (a.dimension.equals(d) && a.contains(x, z)) out.add(a);
        out.sort(Comparator.comparingInt((FillStore.FillArea a) -> a.id).reversed());
        return out;
    }

    public static int count() {
        return all().size();
    }

    /** The active map changed: areas are stored per map host, so read them again. */
    public static void reload() {
        snapshot = null;
        changed();
    }

    public static void add(FillStore.FillArea area) {
        List<FillStore.FillArea> l = new ArrayList<>(all());
        l.add(area);
        save(l);
    }

    public static void delete(int id) {
        List<FillStore.FillArea> l = new ArrayList<>(all());
        l.removeIf(a -> a.id == id);
        save(l);
        IO.execute(() -> FillStore.deleteAreaFiles(id));
    }

    public static void deleteAll() {
        snapshot = List.of();
        IO.execute(FillStore::deleteAllFills);
        changed();
    }

    private static void save(List<FillStore.FillArea> l) {
        snapshot = List.copyOf(l);
        FillStore.saveAreas(l);
        changed();
    }

    private static void changed() {
        generation++;
        MapIntegrations.onFillsChanged();
    }
}
