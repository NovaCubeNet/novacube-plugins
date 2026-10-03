package net.novacube.bridge.model;

import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Data-Transfer-Object für einen ItemStack.
 *
 * Wird vom HTTP-Handler als JSON serialisiert und vom NovaCube-Agent
 * an die API weitergeleitet. Das Dashboard rendert daraus das
 * Inventar-Grid.
 *
 * Felder:
 *  - slot:        Slot-Index im Inventar (0–40 für Survival-Inventar,
 *                0–26 für Ender-Chest)
 *  - type:        Minecraft-Material-Name, z.B. "DIAMOND_SWORD"
 *  - amount:      Stack-Größe (1–64)
 *  - durability:  Verbleibende Haltbarkeit (null = unzerstörbar)
 *  - maxDurability: Maximale Haltbarkeit (für Anzeige der Balken)
 *  - name:        Display-Name (Custom-Name) des Items
 *  - lore:        Item-Lore (mehrzeilige Beschreibung)
 *  - enchantments: Map<Enchantment-Name, Level>
 *  - customModelData: Custom-Model-Data (1.14+)
 *  - potionType:  Trank-Effekt (z.B. "STRENGTH"), null wenn kein Trank
 *  - bannerPatterns: Banner-Muster (optional)
 *  - leatherColor: HEX-String (z.B. "#FF0000") für gefärbte Leder-Rüstung
 *
 * Designentscheidungen: Wir serialisieren NICHT die volle Bukkit-API
 * (zu fragil, ändert sich zwischen Versionen). Stattdessen schicken
 * wir nur die Felder, die das Dashboard braucht — robust, klein, und
 * neue Bukkit-Felder erfordern keine API-Änderungen.
 */
public class ItemStackDto {
    public int slot;
    public String type;            // z.B. "DIAMOND_SWORD"
    public int amount;
    public Integer durability;       // verbleibend
    public Integer maxDurability;    // max
    public String name;              // Display-Name oder null
    public List<String> lore;        // null wenn leer
    public java.util.Map<String, Integer> enchantments;
    public Integer customModelData;
    public String potionType;        // null wenn kein Trank
    public String leatherColor;      // null wenn nicht gefärbt
    public Boolean enchanted;         // quick flag für UI

    public ItemStackDto() {}

    public static ItemStackDto fromBukkit(int slot, ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        ItemStackDto dto = new ItemStackDto();
        dto.slot = slot;
        dto.type = item.getType().name();
        dto.amount = item.getAmount();
        // Haltbarkeit
        if (item.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable) {
            org.bukkit.inventory.meta.Damageable d = (org.bukkit.inventory.meta.Damageable) item.getItemMeta();
            // getDamage() und getMaxDurability() geben in Spigot 1.21
            // beide short zurück — wir casten explizit nach int für
            // saubere JSON-Serialisierung
            dto.durability = (int) d.getDamage();
            dto.maxDurability = (int) item.getType().getMaxDurability();
        }
        // Display-Name & Lore
        if (item.hasItemMeta()) {
            org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
            if (meta.hasDisplayName()) dto.name = meta.getDisplayName();
            if (meta.hasLore()) dto.lore = new ArrayList<>(meta.getLore());
            if (meta.hasCustomModelData()) dto.customModelData = meta.getCustomModelData();
            // Enchantments
            if (meta.hasEnchants()) {
                dto.enchantments = new java.util.LinkedHashMap<>();
                for (java.util.Map.Entry<org.bukkit.enchantments.Enchantment, Integer> e : meta.getEnchants().entrySet()) {
                    // Enchantment.getKey() gibt einen NamespacedKey zurück,
                    // dessen toString() "minecraft:sharpness" formatiert
                    dto.enchantments.put(e.getKey().toString(), e.getValue());
                }
            }
            // Trank-Effekt
            if (meta instanceof org.bukkit.inventory.meta.PotionMeta) {
                org.bukkit.inventory.meta.PotionMeta pm = (org.bukkit.inventory.meta.PotionMeta) meta;
                if (pm.getBasePotionData().getType() != org.bukkit.potion.PotionType.WATER) {
                    dto.potionType = pm.getBasePotionData().getType().name();
                }
            }
            // Leder-Rüstung-Farbe
            if (meta instanceof org.bukkit.inventory.meta.LeatherArmorMeta) {
                org.bukkit.inventory.meta.LeatherArmorMeta lm = (org.bukkit.inventory.meta.LeatherArmorMeta) meta;
                dto.leatherColor = "#" + Integer.toHexString(lm.getColor().asRGB()).toUpperCase();
            }
        }
        dto.enchanted = item.getEnchantments().size() > 0;
        return dto;
    }
}
