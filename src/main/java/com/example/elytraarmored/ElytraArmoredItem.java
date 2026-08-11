package com.example.elytraarmored;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds and dismantles the armored elytra.
 *
 * <p>The key design choice: the combined item <em>is</em> the chestplate, not an elytra wearing a
 * disguise. Minecraft's {@code minecraft:glider} data component makes any equippable item glide,
 * so attaching it to a chestplate gives elytra flight while the item keeps its own sprite, its own
 * armor value, its own trim, and its own durability bar. Nothing is faked with attribute
 * modifiers, and the armor trim shows because it's a real trimmed chestplate.
 *
 * <p>Per the component's rules, a damageable glider only works while its damage is below
 * max_damage - 1, and one durability point is spent per second of flight — so flying and taking
 * hits both wear the same bar. That's the trade-off for a single combined item.
 */
public final class ElytraArmoredItem {

    private final ElytraArmoredPlugin plugin;
    private final NamespacedKey markerKey;
    private final NamespacedKey elytraKey;

    public ElytraArmoredItem(ElytraArmoredPlugin plugin) {
        this.plugin = plugin;
        this.markerKey = new NamespacedKey(plugin, "armored_elytra");
        // The whole original elytra is stashed here, so a split returns exactly what went in:
        // durability, enchantments, custom name, everything.
        this.elytraKey = new NamespacedKey(plugin, "stored_elytra");
    }

    public static boolean isChestplate(ItemStack item) {
        return item != null && item.getType().name().endsWith("_CHESTPLATE");
    }

    public static boolean isElytra(ItemStack item) {
        return item != null && item.getType() == Material.ELYTRA;
    }

    /** True for an item this plugin created. */
    public boolean isCombined(ItemStack item) {
        if (item == null || !isChestplate(item)) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null
                && meta.getPersistentDataContainer().has(markerKey, PersistentDataType.BYTE);
    }

    /**
     * Produces the combined item: the chestplate, plus gliding, plus the original elytra tucked
     * away for later retrieval.
     *
     * @return the combined item, or null if the inputs aren't a plain chestplate and elytra
     */
    public ItemStack combine(ItemStack chestplate, ItemStack elytra) {
        if (!isChestplate(chestplate) || !isElytra(elytra) || isCombined(chestplate)) {
            return null;
        }

        ItemStack result = chestplate.clone();
        result.setAmount(1);

        // ORDER MATTERS. ItemMeta and the data component API are two views of the same item,
        // and writing a component rebuilds the component map from the stack. Calling setData
        // *after* setItemMeta discards the meta we just wrote -- which silently dropped the
        // chestplate's enchantments (and with them the enchanted glint) and its damage value.
        // The component goes on first; the meta write is always last.
        result.setData(DataComponentTypes.GLIDER);

        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return null;
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.set(markerKey, PersistentDataType.BYTE, (byte) 1);
        data.set(elytraKey, PersistentDataType.STRING, serialize(elytra));
        applyLore(meta);
        result.setItemMeta(meta);

        // Belt and braces: confirm the chestplate's own enchantments and wear survived, and
        // restore them if a future API change reorders things again.
        restoreEnchantments(result, chestplate);
        restoreDamage(result, chestplate);
        return result;
    }

    /**
     * The chestplate half of a split: the combined item with gliding and our bookkeeping
     * removed. All wear, enchantments and renaming accumulated while combined are kept, since
     * this is literally the same item minus two pieces of data.
     */
    public ItemStack extractChestplate(ItemStack combined) {
        if (!isCombined(combined)) {
            return null;
        }
        ItemStack chestplate = combined.clone();
        chestplate.setAmount(1);

        // Same ordering rule as combine(): touch the component first, write the meta last.
        chestplate.unsetData(DataComponentTypes.GLIDER);

        ItemMeta meta = chestplate.getItemMeta();
        if (meta != null) {
            PersistentDataContainer data = meta.getPersistentDataContainer();
            data.remove(markerKey);
            data.remove(elytraKey);
            removeLore(meta);
            chestplate.setItemMeta(meta);
        }
        restoreEnchantments(chestplate, combined);
        restoreDamage(chestplate, combined);
        return chestplate;
    }

    /**
     * The elytra half of a split.
     *
     * @param proportionalWear if true, the elytra comes back worn to the same percentage as the
     *                         combined item, rather than exactly as it went in. Preserving is
     *                         friendlier; proportional stops the combination being a way to
     *                         park an elytra in stasis while you fly on chestplate durability.
     */
    public ItemStack extractElytra(ItemStack combined, boolean proportionalWear) {
        if (!isCombined(combined)) {
            return null;
        }
        ItemMeta meta = combined.getItemMeta();
        if (meta == null) {
            return null;
        }
        String stored = meta.getPersistentDataContainer()
                .get(elytraKey, PersistentDataType.STRING);
        if (stored == null) {
            return null;
        }
        ItemStack elytra = deserialize(stored);
        if (elytra == null) {
            return null;
        }
        if (proportionalWear) {
            applyProportionalWear(combined, elytra);
        }
        return elytra;
    }

    /** Mirrors the combined item's damage percentage onto the elytra. */
    private void applyProportionalWear(ItemStack combined, ItemStack elytra) {
        int chestMax = combined.getType().getMaxDurability();
        int elytraMax = elytra.getType().getMaxDurability();
        if (chestMax <= 0 || elytraMax <= 0) {
            return;
        }
        if (!(combined.getItemMeta() instanceof Damageable combinedMeta)
                || !(elytra.getItemMeta() instanceof Damageable elytraMeta)) {
            return;
        }
        double ratio = combinedMeta.getDamage() / (double) chestMax;
        // Never destroy it: an elytra at max damage would be unusable and un-repairable in place.
        int damage = (int) Math.round(Math.min(1.0D, ratio) * elytraMax);
        elytraMeta.setDamage(Math.min(damage, elytraMax - 1));
        elytra.setItemMeta(elytraMeta);
    }



    /** Re-applies any enchantment present on {@code source} that went missing on {@code target}. */
    private void restoreEnchantments(ItemStack target, ItemStack source) {
        for (Map.Entry<Enchantment, Integer> entry : source.getEnchantments().entrySet()) {
            if (target.getEnchantmentLevel(entry.getKey()) != entry.getValue()) {
                target.addUnsafeEnchantment(entry.getKey(), entry.getValue());
            }
        }
    }

    /** Keeps the chestplate's own wear; the item is a chestplate, so its bar is the real one. */
    private void restoreDamage(ItemStack target, ItemStack source) {
        if (source.getItemMeta() instanceof Damageable sourceMeta
                && target.getItemMeta() instanceof Damageable targetMeta
                && targetMeta.getDamage() != sourceMeta.getDamage()) {
            targetMeta.setDamage(sourceMeta.getDamage());
            target.setItemMeta((ItemMeta) targetMeta);
        }
    }

    // ------------------------------------------------------------------ flavour text

    /**
     * Appends the marker line rather than replacing the lore, so a chestplate that already had
     * lore (from another plugin, or a player-written book of a name) keeps it.
     */
    private void applyLore(ItemMeta meta) {
        ElytraArmoredPlugin.Settings settings = plugin.settings();
        if (!settings.loreEnabled) {
            return;
        }
        List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
        // Lore renders italic by default; turning it off explicitly matches vanilla flavour text.
        lore.add(Component.text(settings.loreText, settings.loreColor)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
    }

    /**
     * Removes the marker line on splitting, matched on its plain text so that a change to the
     * configured colour or formatting doesn't leave orphaned lines behind on older items.
     */
    private void removeLore(ItemMeta meta) {
        List<Component> lore = meta.lore();
        if (lore == null || lore.isEmpty()) {
            return;
        }
        String marker = plugin.settings().loreText;
        List<Component> remaining = new ArrayList<>();
        for (Component line : lore) {
            if (!PlainTextComponentSerializer.plainText().serialize(line).equals(marker)) {
                remaining.add(line);
            }
        }
        meta.lore(remaining.isEmpty() ? null : remaining);
    }

    // ------------------------------------------------------------------ serialization

    /**
     * Stores the elytra as YAML rather than raw bytes. ItemStack is ConfigurationSerializable,
     * which is long-standing stable API, so a stored item stays readable across version bumps.
     */
    private String serialize(ItemStack item) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("item", item);
        return yaml.saveToString();
    }

    private ItemStack deserialize(String raw) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(raw);
        } catch (InvalidConfigurationException ex) {
            plugin.getLogger().warning("Could not read a stored elytra: " + ex.getMessage());
            return null;
        }
        return yaml.getItemStack("item");
    }
}
