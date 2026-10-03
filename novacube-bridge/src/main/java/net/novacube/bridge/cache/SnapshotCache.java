package net.novacube.bridge.cache;

import net.novacube.bridge.model.EnderChestSnapshot;
import net.novacube.bridge.model.PlayerInventorySnapshot;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hält den letzten Inventar- und Ender-Chest-Snapshot für jeden Spieler
 * im RAM. Wird beim Join einmal erfasst und in regelmäßigen Intervallen
 * (10s) aktualisiert, damit das Dashboard auch für offline Spieler
 * aktuelle Daten liefern kann.
 *
 * Designentscheidungen:
 *  - Snapshot bei Join (synchron) — Dashboard hat sofort etwas zum Anzeigen
 *  - Periodisches Refresh im Hintergrund — hält die Daten für offline
 *    Spieler frisch
 *  - Thread-safe via ConcurrentHashMap — HTTP-Handler läuft im Netty-Thread,
 *    Bukkit-Listener im Server-Thread
 *  - Keine Persistierung — bei Server-Restart sind die Caches leer, das
 *    Dashboard zeigt dann leere Inventare bis der Spieler wieder online ist
 *    (acceptable — der Server läuft ja eh neu)
 */
public class SnapshotCache implements Listener {
    private final Map<UUID, PlayerInventorySnapshot> inventoryCache = new ConcurrentHashMap<>();
    private final Map<UUID, EnderChestSnapshot> enderChestCache = new ConcurrentHashMap<>();

    private final long refreshIntervalTicks;  // Bukkit-Ticks (20 = 1s)
    private long lastRefreshTick = 0;

    public SnapshotCache(long refreshIntervalTicks) {
        this.refreshIntervalTicks = refreshIntervalTicks;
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
        inventoryCache.clear();
        enderChestCache.clear();
    }
}
