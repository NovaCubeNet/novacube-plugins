package net.novacube.bridge.cache;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.novacube.bridge.model.EnderChestSnapshot;
import net.novacube.bridge.model.PlayerInventorySnapshot;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Hält den letzten Inventar- und Ender-Chest-Snapshot für jeden Spieler
 * im RAM UND auf der Platte (plugins/NovaCubeBridge/snapshots/<uuid>.json).
 * Wird beim Join einmal erfasst und in regelmäßigen Intervallen (10s)
 * aktualisiert, damit das Dashboard auch für offline Spieler aktuelle
 * Daten liefern kann.
 *
 * Designentscheidungen:
 *  - Snapshot bei Join (synchron) — Dashboard hat sofort etwas zum Anzeigen
 *  - Periodisches Refresh im Hintergrund — hält die Daten für offline
 *    Spieler frisch
 *  - Thread-safe via ConcurrentHashMap — HTTP-Handler läuft im Netty-Thread,
 *    Bukkit-Listener im Server-Thread
 *  - Persistenz (Bugreport 21.10.: Nach einem Server-Restart war der
 *    RAM-Cache leer und das Dashboard zeigte offline Spielern "no
 *    snapshot"). Geschrieben wird nur, wenn sich der serialisierte
 *    Snapshot GEÄNDERT hat — der 10s-Refresh läuft also ohne IO-Churn.
 *    Die Schreibvorgänge laufen auf einem eigenen Thread, nicht auf dem
 *    Main-Thread.
 */
public class SnapshotCache implements Listener {
    private final Map<UUID, PlayerInventorySnapshot> inventoryCache = new ConcurrentHashMap<>();
    private final Map<UUID, EnderChestSnapshot> enderChestCache = new ConcurrentHashMap<>();
    /** Zuletzt geschriebener JSON-Stand je Spieler — Änderungs-Detektor. */
    private final Map<UUID, String> lastSavedJson = new ConcurrentHashMap<>();

    private final long refreshIntervalTicks;  // Bukkit-Ticks (20 = 1s)
    private long lastRefreshTick = 0;

    private final Path snapshotsDir;
    private final Gson gson;
    private final ExecutorService ioExecutor;
    private final org.bukkit.plugin.java.JavaPlugin plugin;

    public SnapshotCache(long refreshIntervalTicks, File dataFolder, Gson gson, org.bukkit.plugin.java.JavaPlugin plugin) {
        this.refreshIntervalTicks = refreshIntervalTicks;
        this.gson = gson;
        this.plugin = plugin;
        this.snapshotsDir = new File(dataFolder, "snapshots").toPath();
        this.ioExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "NovaCube-Bridge-Snapshots");
            t.setDaemon(true);
            return t;
        });
        loadPersisted();
    }

    /** Startet keine neuen Schreibvorgänge mehr und wartet kurz auf offene. */
    public void shutdown() {
        ioExecutor.shutdown();
        try {
            ioExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        // Erster Snapshot direkt beim Join — das Dashboard kann
        // sofort Daten abrufen, sobald der Spieler online ist.
        refresh(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        // Letzter Snapshot vor dem Verlassen — wichtig, weil die
        // Spieler-Daten nach Quit nicht mehr ohne weiteres zugänglich
        // sind (Ender-Chest wird materialisiert, Items verschwinden).
        Player p = event.getPlayer();
        try {
            inventoryCache.put(p.getUniqueId(), PlayerInventorySnapshot.capture(p));
            enderChestCache.put(p.getUniqueId(), EnderChestSnapshot.capture(p));
            persist(p.getUniqueId());
        } catch (Throwable t) {
            // Spieler ist schon halb entladen — wir behalten den letzten
            // Snapshot, den wir beim Join gemacht haben
        }
    }

    /**
     * Vom Tick-Loop aufgerufen — aktualisiert ALLE online Spieler
     * periodisch. Hintergrund: Auch nach 10 Minuten Minecraft-Spiel
     * wollen wir frische Daten für den Fall, dass der Spieler gleich
     * offline geht und das Dashboard nachschaut.
     */
    public void onTick(long currentTick, Iterable<? extends Player> onlinePlayers) {
        if (currentTick - lastRefreshTick < refreshIntervalTicks) return;
        lastRefreshTick = currentTick;
        for (Player p : onlinePlayers) {
            try { refresh(p); } catch (Throwable ignored) {}
        }
    }

    private void refresh(Player p) {
        try {
            inventoryCache.put(p.getUniqueId(), PlayerInventorySnapshot.capture(p));
            enderChestCache.put(p.getUniqueId(), EnderChestSnapshot.capture(p));
            persist(p.getUniqueId());
        } catch (Throwable t) {
            // Bukkit wirft manchmal, wenn der Spieler während des
            // Captures teleportiert oder das Inventar verändert wird
        }
    }

    public PlayerInventorySnapshot getInventory(UUID uuid) {
        return inventoryCache.get(uuid);
    }

    public EnderChestSnapshot getEnderChest(UUID uuid) {
        return enderChestCache.get(uuid);
    }

    /**
     * Wenn der Spieler online ist, frischen Snapshot ERZWINGEN (z.B.
     * direkt vor dem HTTP-Response, damit der User die aktuellsten
     * Daten sieht). Wird vom HTTP-Handler aufgerufen.
     */
    public void forceRefresh(Player p) {
        if (p != null && p.isOnline()) refresh(p);
    }

    public void clear() {
        // NUR den RAM leeren — die Dateien sind die Persistenz und
        // bleiben (aufgerufen beim Plugin-Disable, siehe shutdown()).
        inventoryCache.clear();
        enderChestCache.clear();
    }

    // ── Persistenz ───────────────────────────────────────────────

    /**
     * Serialisiert den aktuellen Stand und schreibt ihn ASYNCHRON, wenn
     * er sich gegenüber dem letzten Schreibvorgang geändert hat. Läuft
     * im Bukkit-Main-Thread — Serialisierung ist billig (wenige KB),
     * das File-IO macht der ioExecutor.
     */
    private void persist(UUID uuid) {
        try {
            PlayerInventorySnapshot inv = inventoryCache.get(uuid);
            EnderChestSnapshot ec = enderChestCache.get(uuid);
            if (inv == null && ec == null) return;
            JsonObject root = new JsonObject();
            if (inv != null) root.add("inventory", gson.toJsonTree(inv));
            if (ec != null) root.add("enderchest", gson.toJsonTree(ec));
            root.addProperty("savedAt", System.currentTimeMillis());
            String json = gson.toJson(root);
            String previous = lastSavedJson.put(uuid, json);
            if (json.equals(previous)) return; // nichts geändert — kein IO
            ioExecutor.submit(() -> {
                try {
                    Files.createDirectories(snapshotsDir);
                    Files.writeString(snapshotsDir.resolve(uuid + ".json"), json);
                } catch (IOException e) {
                    plugin.getLogger().warning("Snapshot konnte nicht gespeichert werden (" + uuid + "): " + e.getMessage());
                }
            });
        } catch (Throwable t) {
            // Persistenz darf den Capture-Pfad nie zum Absturz bringen
        }
    }

    /** Lädt alle gespeicherten Snapshots beim Plugin-Start. */
    private void loadPersisted() {
        if (!Files.isDirectory(snapshotsDir)) return;
        try (Stream<Path> files = Files.list(snapshotsDir)) {
            files.filter(f -> f.getFileName().toString().endsWith(".json")).forEach(f -> {
                try {
                    String name = f.getFileName().toString().replace(".json", "");
                    UUID uuid = UUID.fromString(name);
                    String content = Files.readString(f);
                    JsonObject root = JsonParser.parseString(content).getAsJsonObject();
                    if (root.has("inventory")) {
                        PlayerInventorySnapshot inv = gson.fromJson(root.get("inventory"), PlayerInventorySnapshot.class);
                        if (inv != null) inventoryCache.put(uuid, inv);
                    }
                    if (root.has("enderchest")) {
                        EnderChestSnapshot ec = gson.fromJson(root.get("enderchest"), EnderChestSnapshot.class);
                        if (ec != null) enderChestCache.put(uuid, ec);
                    }
                    lastSavedJson.put(uuid, content);
                } catch (Exception e) {
                    plugin.getLogger().warning("Snapshot-Datei unlesbar, übersprungen: " + f.getFileName());
                }
            });
            if (!inventoryCache.isEmpty()) {
                plugin.getLogger().info(inventoryCache.size() + " Spieler-Snapshot(s) von der Platte geladen.");
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Konnte Snapshots-Ordner nicht lesen: " + e.getMessage());
        }
    }
}
