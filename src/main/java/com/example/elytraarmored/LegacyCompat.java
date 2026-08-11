package com.example.elytraarmored;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Recognises armored elytras made by other implementations and rebuilds them as ours.
 *
 * <p>Every implementation marks its item differently, and those markers aren't documented
 * anywhere reliable, so detection is driven entirely by rules in config.yml rather than by
 * guesses baked into the code. The {@code inspect} command dumps everything about a held item
 * that a rule can match on, which is how an admin writes a rule for whatever they actually have.
 */
public final class LegacyCompat {

    /**
     * One detection rule. Every condition that is set must match; conditions left unset are
     * ignored, so a rule can be as loose or as strict as the situation needs.
     */
    public record Rule(String name,
                       Material material,
                       List<String> requiredPdcKeys,
                       Integer customModelData,
                       String nameContains,
                       String loreContains,
                       Material chestplate,
                       boolean transferEnchantments,
                       boolean proportionalChestplateWear) {
    }

    private final ElytraArmoredPlugin plugin;
    private final ElytraArmoredItem items;

    public LegacyCompat(ElytraArmoredPlugin plugin, ElytraArmoredItem items) {
        this.plugin = plugin;
        this.items = items;
    }

    /** Reads the rule list from config.yml, skipping and reporting anything malformed. */
    public static List<Rule> loadRules(ElytraArmoredPlugin plugin) {
        List<Rule> rules = new ArrayList<>();
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("compatibility.rules");
        if (section == null) {
            return rules;
        }
        for (String key : section.getKeys(false)) {
            ConfigurationSection r = section.getConfigurationSection(key);
            if (r == null) {
                continue;
            }
            Material material = matchMaterial(r.getString("material", "ELYTRA"));
            Material chestplate = matchMaterial(r.getString("chestplate", ""));
            if (chestplate == null || !ElytraArmoredItem.isChestplate(new ItemStack(chestplate))) {
                plugin.getLogger().warning("Compatibility rule '" + key
                        + "' has a missing or invalid 'chestplate'; skipping it.");
                continue;
            }
            Integer cmd = r.contains("custom-model-data") ? r.getInt("custom-model-data") : null;
            rules.add(new Rule(
                    key,
                    material == null ? Material.ELYTRA : material,
                    r.getStringList("pdc-keys"),
                    cmd,
                    emptyToNull(r.getString("name-contains")),
                    emptyToNull(r.getString("lore-contains")),
                    chestplate,
                    r.getBoolean("transfer-enchantments", true),
                    "proportional".equalsIgnoreCase(r.getString("chestplate-durability", "full"))));
        }
        return rules;
    }

    /** @return the first matching rule, or null if this isn't a foreign armored elytra */
    public Rule match(ItemStack item) {
        if (item == null || item.getType() == Material.AIR || items.isCombined(item)) {
            return null;
        }
        for (Rule rule : plugin.rules()) {
            if (matches(item, rule)) {
                return rule;
            }
        }
        return null;
    }

    private boolean matches(ItemStack item, Rule rule) {
        if (item.getType() != rule.material()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }

        for (String raw : rule.requiredPdcKeys()) {
            NamespacedKey key = parseKey(raw);
            if (key == null || !hasAnyValue(meta.getPersistentDataContainer(), key)) {
                return false;
            }
        }
        if (rule.customModelData() != null && !rule.customModelData().equals(readCustomModelData(meta))) {
            return false;
        }
        if (rule.nameContains() != null) {
            String name = plain(meta.displayName());
            if (name == null || !name.toLowerCase(Locale.ROOT)
                    .contains(rule.nameContains().toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        if (rule.loreContains() != null) {
            boolean found = false;
            List<Component> lore = meta.lore();
            if (lore != null) {
                for (Component line : lore) {
                    if (plain(line).toLowerCase(Locale.ROOT)
                            .contains(rule.loreContains().toLowerCase(Locale.ROOT))) {
                        found = true;
                        break;
                    }
                }
            }
            if (!found) {
                return false;
            }
        }
        // A rule with no conditions at all would convert every plain elytra on the server.
        return !rule.requiredPdcKeys().isEmpty() || rule.customModelData() != null
                || rule.nameContains() != null || rule.loreContains() != null;
    }

    /**
     * Rebuilds a foreign item as ours.
     *
     * <p>Both halves are constructed fresh rather than edited, which drops the other plugin's
     * attribute modifiers and bookkeeping automatically — the armor value now comes from a real
     * chestplate, so none of that is needed any more.
     */
    public ItemStack convert(ItemStack legacy, Rule rule) {
        ItemMeta legacyMeta = legacy.getItemMeta();
        if (legacyMeta == null) {
            return null;
        }

        int legacyDamage = legacyMeta instanceof Damageable damageable ? damageable.getDamage() : 0;
        int legacyMax = legacy.getType().getMaxDurability();

        ItemStack chestplate = new ItemStack(rule.chestplate());
        ItemMeta chestMeta = chestplate.getItemMeta();
        if (chestMeta != null) {
            if (legacyMeta.hasDisplayName()) {
                chestMeta.displayName(legacyMeta.displayName());
            }
            if (rule.proportionalChestplateWear() && legacyMax > 0
                    && chestMeta instanceof Damageable chestDamageable) {
                int chestMax = rule.chestplate().getMaxDurability();
                double ratio = Math.min(1.0D, legacyDamage / (double) legacyMax);
                chestDamageable.setDamage(Math.min((int) Math.round(ratio * chestMax), chestMax - 1));
            }
            chestplate.setItemMeta(chestMeta);
        }
        if (rule.transferEnchantments()) {
            for (Map.Entry<Enchantment, Integer> entry : legacy.getEnchantments().entrySet()) {
                // Unsafe because a chestplate may not natively accept an elytra enchantment.
                chestplate.addUnsafeEnchantment(entry.getKey(), entry.getValue());
            }
        }

        // The elytra that will be returned if this is ever split: a clean one carrying the
        // legacy item's wear and enchantments, with the other plugin's markers left behind.
        ItemStack elytra = new ItemStack(Material.ELYTRA);
        ItemMeta elytraMeta = elytra.getItemMeta();
        if (elytraMeta instanceof Damageable elytraDamageable && legacyMax > 0) {
            elytraDamageable.setDamage(Math.min(legacyDamage, Material.ELYTRA.getMaxDurability() - 1));
            elytra.setItemMeta(elytraMeta);
        }
        for (Map.Entry<Enchantment, Integer> entry : legacy.getEnchantments().entrySet()) {
            elytra.addUnsafeEnchantment(entry.getKey(), entry.getValue());
        }

        return items.combine(chestplate, elytra);
    }

    /**
     * Everything about an item that a rule can match on. This exists because no amount of
     * research reliably documents how each implementation marks its items — reading it off a
     * real one is the only dependable way.
     */
    public List<String> inspect(ItemStack item) {
        List<String> lines = new ArrayList<>();
        if (item == null || item.getType() == Material.AIR) {
            lines.add("Not holding anything.");
            return lines;
        }
        lines.add("material: " + item.getType().name());

        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            lines.add("(no item meta)");
            return lines;
        }

        lines.add("name-contains candidate: " + (meta.hasDisplayName() ? plain(meta.displayName()) : "<none>"));

        List<Component> lore = meta.lore();
        if (lore == null || lore.isEmpty()) {
            lines.add("lore: <none>");
        } else {
            for (Component line : lore) {
                lines.add("lore-contains candidate: " + plain(line));
            }
        }

        Integer cmd = readCustomModelData(meta);
        lines.add("custom-model-data: " + (cmd == null ? "<none>" : cmd));

        if (meta instanceof Damageable damageable) {
            lines.add("damage: " + damageable.getDamage() + "/" + item.getType().getMaxDurability());
        }

        Map<Enchantment, Integer> enchants = item.getEnchantments();
        lines.add("enchantments: " + (enchants.isEmpty() ? "<none>" : enchants.size() + " present"));

        PersistentDataContainer container = meta.getPersistentDataContainer();
        if (container.getKeys().isEmpty()) {
            lines.add("pdc-keys: <none>");
        } else {
            for (NamespacedKey key : container.getKeys()) {
                lines.add("pdc-keys candidate: " + key + describeValue(container, key));
            }
        }
        return lines;
    }

    /** Best-effort peek at a PDC value without knowing its declared type. */
    private String describeValue(PersistentDataContainer container, NamespacedKey key) {
        if (container.has(key, PersistentDataType.STRING)) {
            String value = container.get(key, PersistentDataType.STRING);
            if (value != null) {
                return " = " + (value.length() > 40 ? value.substring(0, 40) + "..." : value);
            }
        }
        if (container.has(key, PersistentDataType.INTEGER)) {
            return " = " + container.get(key, PersistentDataType.INTEGER);
        }
        if (container.has(key, PersistentDataType.BYTE)) {
            return " = " + container.get(key, PersistentDataType.BYTE);
        }
        return "";
    }

    /** True if the key exists under any type; avoids needing to know the type in advance. */
    private boolean hasAnyValue(PersistentDataContainer container, NamespacedKey key) {
        return container.getKeys().contains(key);
    }

    private static NamespacedKey parseKey(String raw) {
        if (raw == null || !raw.contains(":")) {
            return null;
        }
        String[] parts = raw.split(":", 2);
        try {
            return new NamespacedKey(parts[0].toLowerCase(Locale.ROOT), parts[1].toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * The int form of custom model data has been deprecated in favour of a component that holds
     * floats, so reading it may throw on some builds. Treated as absent rather than fatal.
     */
    private Integer readCustomModelData(ItemMeta meta) {
        try {
            return meta.hasCustomModelData() ? meta.getCustomModelData() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String plain(Component component) {
        return component == null ? null : PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Material matchMaterial(String name) {
        return name == null || name.isBlank()
                ? null
                : Material.matchMaterial(name.toUpperCase(Locale.ROOT));
    }
}
