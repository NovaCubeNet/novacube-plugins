package net.novacube.bridge.model;

import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Ender-Chest-Inventar eines Spielers.
 *
 * Slot-Mapping:
 *  - 0–26:  3×9-Grid (oben links nach unten rechts)
 *
 * HINWEIS: Auf Servern, wo Ender-Chests pro Spieler materialisiert
 * werden (Standard-Spigot-Verhalten), können wir nur lesen solange
 * der Spieler online ist. Wir cachen den letzten Snapshot im RAM und
 * antworten auch für offline Spieler mit dem letzten bekannten Stand.
 */
public class EnderChestSnapshot {
    public UUID playerUuid;
    public String playerName;
    public long capturedAt;
    public List<ItemStackDto> items;
    public int totalSlots = 27;

    public EnderChestSnapshot() {}

    public static EnderChestSnapshot capture(Player player) {
        if (player == null) return null;
        Inventory ender = player.getEnderChest();
        EnderChestSnapshot snap = new EnderChestSnapshot();
        snap.playerUuid = player.getUniqueId();
        snap.playerName = player.getName();
        snap.capturedAt = System.currentTimeMillis();
        snap.items = new ArrayList<>(27);
        for (int i = 0; i < 27; i++) {
            ItemStack item = ender.getItem(i);
            ItemStackDto dto = ItemStackDto.fromBukkit(i, item);
            if (dto != null) snap.items.add(dto);
        }
        return snap;
    }
}
