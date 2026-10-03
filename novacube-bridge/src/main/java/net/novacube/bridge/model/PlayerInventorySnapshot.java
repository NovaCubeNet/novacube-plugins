package net.novacube.bridge.model;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Komplettes Survival-Inventar eines Spielers, serialisiert für den
 * NovaCube-Agent.
 *
 * Slot-Mapping (siehe https://wiki.vg/Inventory):
 *  - 0–8:   Hotbar (von links nach rechts)
 *  - 9–35:  Main-Inventar (3×9, oben links nach unten rechts)
 *  - 36–39: Armor (Helm, Brust, Hose, Schuhe)
 *  - 40:    Off-Hand (Schild, Karte, etc.)
 *
 * Das Dashboard stellt die Slots in 4 Bereichen dar:
 *  - Hotbar (1×9) ganz unten
 *  - Main (3×9) darüber
 *  - Armor (1×4) oben links + Off-Hand oben rechts
 */
public class PlayerInventorySnapshot {
    public UUID playerUuid;
    public String playerName;
    public long capturedAt;     // ms epoch
    public List<ItemStackDto> items;   // sortiert nach slot
    public int totalSlots = 41;

    public PlayerInventorySnapshot() {}

    public static PlayerInventorySnapshot capture(Player player) {
        if (player == null) return null;
        PlayerInventory inv = player.getInventory();
        PlayerInventorySnapshot snap = new PlayerInventorySnapshot();
        snap.playerUuid = player.getUniqueId();
        snap.playerName = player.getName();
        snap.capturedAt = System.currentTimeMillis();
        snap.items = new ArrayList<>(41);

        // 1. Hotbar (Slot 0-8 im PlayerInventory-Array, aber für die
        //    API serialisieren wir sie als Slots 0-8)
        for (int i = 0; i < 9; i++) {
            ItemStackDto dto = ItemStackDto.fromBukkit(i, inv.getItem(i));
            if (dto != null) snap.items.add(dto);
        }
        // 2. Main-Inventar (Slot 9-35 in PlayerInventory → Slots 9-35)
        for (int i = 9; i < 36; i++) {
            ItemStackDto dto = ItemStackDto.fromBukkit(i, inv.getItem(i));
            if (dto != null) snap.items.add(dto);
        }
        // 3. Armor (Helm=36, Brust=37, Hose=38, Schuhe=39)
        ItemStack[] armor = inv.getArmorContents();
        int[] armorSlots = { 36, 37, 38, 39 };
        for (int i = 0; i < armor.length; i++) {
            ItemStackDto dto = ItemStackDto.fromBukkit(armorSlots[i], armor[i]);
            if (dto != null) snap.items.add(dto);
        }
        // 4. Off-Hand (Slot 40)
        ItemStack offhand = inv.getItemInOffHand();
        ItemStackDto offDto = ItemStackDto.fromBukkit(40, offhand);
        if (offDto != null) snap.items.add(offDto);

        return snap;
    }
}
