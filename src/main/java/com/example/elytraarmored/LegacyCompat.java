package com.example.elytraarmored;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.io.BukkitObjectInputStream;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.Base64;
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
                       String chestplateFromPdc,
                       String elytraFromPdc,
                       boolean transferEnchantments,
                       boolean proportionalChestplateWear,
                       boolean allowFallback) {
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
            String chestplateFromPdc = emptyToNull(r.getString("chestplate-from-pdc"));
            String elytraFromPdc = emptyToNull(r.getString("elytra-from-pdc"));

            // 'chestplate' is the fallback when nothing can be read from storage; one or the
            // other must be present or the rule can't produce anything.
            if (chestplate != null && !ElytraArmoredItem.isChestplate(new ItemStack(chestplate))) {
                plugin.getLogger().warning("Compatibility rule '" + key
                        + "' has an invalid 'chestplate'; skipping it.");
                continue;
            }
            if (chestplate == null && chestplateFromPdc == null) {
                plugin.getLogger().warning("Compatibility rule '" + key
                        + "' needs either 'chestplate' or 'chestplate-from-pdc'; skipping it.");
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
                    chestplateFromPdc,
                    elytraFromPdc,
                    r.getBoolean("transfer-enchantments", true),
                    "proportional".equalsIgnoreCase(r.getString("chestplate-durability", "full")),
                    r.getBoolean("allow-fallback", false)));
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

        PersistentDataContainer container = legacyMeta.getPersistentDataContainer();

        // Prefer the chestplate the other plugin stashed away: it carries the real material,
        // trim, enchantments and custom name, so one rule covers every armor tier and nobody
        // loses a trim in the migration.
        ItemStack stored = null;
        if (rule.chestplateFromPdc() != null) {
            NamespacedKey key = parseKey(rule.chestplateFromPdc());
            if (key != null) {
                stored = decodeStoredItem(container, key);
            }
            if (stored != null && !ElytraArmoredItem.isChestplate(stored)) {
                stored = null; // decoded something, but not a chestplate
            }
            if (stored == null) {
                // Substituting a plain chestplate here is what produced an unenchanted item
                // wearing the elytra's damage. Refusing is better: the player keeps a working
                // legacy item until the decoder is fixed.
                plugin.getLogger().severe("Rule '" + rule.name() + "': could NOT decode a "
                        + "chestplate from " + rule.chestplateFromPdc() + ".");
                if (key != null) {
                    plugin.getLogger().severe("  " + describeRaw(container, key));
                }
                if (!rule.allowFallback()) {
                    plugin.getLogger().severe("  Leaving this item unconverted. Send the line "
                            + "above to have the decoder updated, or set allow-fallback: true "
                            + "on the rule to accept a plain " + rule.chestplate() + " instead.");
                    return null;
                }
                plugin.getLogger().warning("  allow-fallback is on, so a plain "
                        + rule.chestplate() + " is being substituted. Enchantments and trim "
                        + "from the original chestplate are lost.");
            }
        }
        if (stored == null && rule.chestplate() == null) {
            return null;
        }

        boolean fromStorage = stored != null;
        ItemStack chestplate = fromStorage ? stored.clone() : new ItemStack(rule.chestplate());
        chestplate.setAmount(1);
        ItemMeta chestMeta = chestplate.getItemMeta();
        if (chestMeta != null && !fromStorage) {
            if (legacyMeta.hasDisplayName()) {
                chestMeta.displayName(legacyMeta.displayName());
            }
            // Only if explicitly asked for. The elytra's wear is not the chestplate's wear, and
            // carrying it across gives a brand-new chestplate a chunk missing from its bar.
            if (rule.proportionalChestplateWear() && legacyMax > 0
                    && chestMeta instanceof Damageable chestDamageable) {
                int chestMax = rule.chestplate().getMaxDurability();
                double ratio = Math.min(1.0D, legacyDamage / (double) legacyMax);
                chestDamageable.setDamage(Math.min((int) Math.round(ratio * chestMax), chestMax - 1));
            }
            chestplate.setItemMeta(chestMeta);
        }
        if (rule.transferEnchantments() && !fromStorage) {
            for (Map.Entry<Enchantment, Integer> entry : legacy.getEnchantments().entrySet()) {
                // Unsafe because a chestplate may not natively accept an elytra enchantment.
                chestplate.addUnsafeEnchantment(entry.getKey(), entry.getValue());
            }
        }

        if (fromStorage) {
            debugItem("recovered chestplate", chestplate);
        }

        // The elytra that will be returned if this is ever split: a clean one carrying the
        // legacy item's wear and enchantments, with the other plugin's markers left behind.
        ItemStack elytra = null;
        if (rule.elytraFromPdc() != null) {
            NamespacedKey key = parseKey(rule.elytraFromPdc());
            if (key != null) {
                ItemStack decoded = decodeStoredItem(container, key);
                if (decoded != null && ElytraArmoredItem.isElytra(decoded)) {
                    elytra = decoded.clone();
                    elytra.setAmount(1);
                }
            }
        }
        if (elytra != null) {
            return items.combine(chestplate, elytra);
        }

        elytra = new ItemStack(Material.ELYTRA);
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
     * Describes a PDC value that failed to decode, in enough detail to identify the format:
     * its length and the leading bytes, which is what distinguishes the common encodings.
     */
    private String describeRaw(PersistentDataContainer container, NamespacedKey key) {
        if (container.has(key, PersistentDataType.BYTE_ARRAY)) {
            byte[] bytes = container.get(key, PersistentDataType.BYTE_ARRAY);
            if (bytes == null || bytes.length == 0) {
                return "value at " + key + " is an empty byte array.";
            }
            StringBuilder head = new StringBuilder();
            for (int i = 0; i < Math.min(12, bytes.length); i++) {
                head.append(String.format("%02X ", bytes[i]));
            }
            String ascii = new String(bytes, 0, Math.min(48, bytes.length), StandardCharsets.UTF_8)
                    .replaceAll("[^\\p{Print}]", ".");
            return "value at " + key + " is " + bytes.length + " bytes; starts with "
                    + head.toString().trim() + " | as text: " + ascii;
        }
        if (container.has(key, PersistentDataType.STRING)) {
            String raw = container.get(key, PersistentDataType.STRING);
            return "value at " + key + " is a string of length "
                    + (raw == null ? 0 : raw.length()) + ": " + truncate(String.valueOf(raw));
        }
        if (container.has(key, PersistentDataType.TAG_CONTAINER)) {
            return "value at " + key + " is a nested container: " + describeValue(container, key);
        }
        return "no value found at " + key + " (is the key spelled correctly?)";
    }

    /** Logs what a decoded item actually turned out to be, so a bad migration is visible. */
    private void debugItem(String label, ItemStack item) {
        int damage = item.getItemMeta() instanceof Damageable d ? d.getDamage() : 0;
        plugin.getLogger().info(label + ": " + item.getType()
                + ", damage " + damage + "/" + item.getType().getMaxDurability()
                + ", " + item.getEnchantments().size() + " enchantment(s)");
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
                // Anything that looks like a stored item gets a decode attempt reported here,
                // so a failure is visible before converting rather than after.
                if (container.has(key, PersistentDataType.BYTE_ARRAY)
                        || key.getKey().toLowerCase(Locale.ROOT).contains("storage")) {
                    ItemStack decoded = decodeStoredItem(container, key);
                    if (decoded == null) {
                        lines.add("  -> DECODE FAILED. " + describeRaw(container, key));
                    } else {
                        int damage = decoded.getItemMeta() instanceof Damageable d ? d.getDamage() : 0;
                        lines.add("  -> decoded: " + decoded.getType()
                                + ", damage " + damage + "/" + decoded.getType().getMaxDurability()
                                + ", " + decoded.getEnchantments().size() + " enchantment(s)");
                    }
                }
            }
        }
        return lines;
    }

    /**
     * Best-effort peek at a PDC value without knowing its declared type. Probes every type,
     * not just the common three — a key whose value doesn't print is exactly the key most
     * likely to be holding the interesting data.
     */
    private String describeValue(PersistentDataContainer container, NamespacedKey key) {
        if (container.has(key, PersistentDataType.STRING)) {
            return " = " + truncate(String.valueOf(container.get(key, PersistentDataType.STRING)));
        }
        if (container.has(key, PersistentDataType.INTEGER)) {
            return " = " + container.get(key, PersistentDataType.INTEGER);
        }
        if (container.has(key, PersistentDataType.BYTE)) {
            return " = " + container.get(key, PersistentDataType.BYTE);
        }
        if (container.has(key, PersistentDataType.BOOLEAN)) {
            return " = " + container.get(key, PersistentDataType.BOOLEAN);
        }
        if (container.has(key, PersistentDataType.LONG)) {
            return " = " + container.get(key, PersistentDataType.LONG);
        }
        if (container.has(key, PersistentDataType.DOUBLE)) {
            return " = " + container.get(key, PersistentDataType.DOUBLE);
        }
        if (container.has(key, PersistentDataType.BYTE_ARRAY)) {
            byte[] bytes = container.get(key, PersistentDataType.BYTE_ARRAY);
            return " = <" + (bytes == null ? 0 : bytes.length) + " bytes; a serialized item?>";
        }
        if (container.has(key, PersistentDataType.TAG_CONTAINER)) {
            PersistentDataContainer nested = container.get(key, PersistentDataType.TAG_CONTAINER);
            if (nested == null) {
                return " = <empty container>";
            }
            StringBuilder sb = new StringBuilder(" = {");
            boolean first = true;
            for (NamespacedKey inner : nested.getKeys()) {
                if (!first) {
                    sb.append(", ");
                }
                sb.append(inner.getKey()).append(describeValue(nested, inner));
                first = false;
            }
            return sb.append("}").toString();
        }
        return " = <present, unrecognised type>";
    }

    private static String truncate(String value) {
        return value.length() > 60 ? value.substring(0, 60) + "..." : value;
    }

    /**
     * Pulls a real ItemStack out of a foreign PDC entry. Implementations store items in
     * several different ways, so each is tried in turn rather than assuming one.
     */
    public ItemStack decodeStoredItem(PersistentDataContainer container, NamespacedKey key) {
        if (!container.getKeys().contains(key)) {
            return null;
        }
        // Raw serialized bytes. There are two common encodings and they are not compatible,
        // so both are tried: Bukkit's own item byte format, and Java serialization via
        // BukkitObjectOutputStream (which is bulkier -- a few hundred bytes for one item).
        if (container.has(key, PersistentDataType.BYTE_ARRAY)) {
            byte[] bytes = container.get(key, PersistentDataType.BYTE_ARRAY);
            if (bytes != null && bytes.length > 0) {
                try {
                    return ItemStack.deserializeBytes(bytes);
                } catch (RuntimeException ignored) {
                    // Not that format; try the next.
                }
                ItemStack fromStream = fromBukkitObjectStream(bytes);
                if (fromStream != null) {
                    return fromStream;
                }
                // Some plugins store the YAML or base64 text as raw bytes.
                ItemStack fromText = fromText(new String(bytes, StandardCharsets.UTF_8));
                if (fromText != null) {
                    return fromText;
                }
            }
        }
        // A string: serialized YAML, base64 of either byte format, or just a material name.
        if (container.has(key, PersistentDataType.STRING)) {
            String raw = container.get(key, PersistentDataType.STRING);
            ItemStack decoded = fromText(raw);
            if (decoded != null) {
                return decoded;
            }
        }
        // A nested container describing the item field by field.
        if (container.has(key, PersistentDataType.TAG_CONTAINER)) {
            PersistentDataContainer nested = container.get(key, PersistentDataType.TAG_CONTAINER);
            if (nested != null) {
                return fromNested(nested);
            }
        }
        return null;
    }

    /** Reads a field-by-field representation, accepting the usual names for the type field. */
    private ItemStack fromNested(PersistentDataContainer nested) {
        Material material = null;
        for (NamespacedKey inner : nested.getKeys()) {
            String field = inner.getKey().toLowerCase(Locale.ROOT);
            if ((field.equals("material") || field.equals("type") || field.equals("id"))
                    && nested.has(inner, PersistentDataType.STRING)) {
                material = matchMaterial(nested.get(inner, PersistentDataType.STRING));
            }
        }
        if (material == null) {
            return null;
        }
        ItemStack item = new ItemStack(material);
        for (NamespacedKey inner : nested.getKeys()) {
            if (inner.getKey().toLowerCase(Locale.ROOT).equals("damage")
                    && nested.has(inner, PersistentDataType.INTEGER)) {
                Integer damage = nested.get(inner, PersistentDataType.INTEGER);
                if (damage != null && item.getItemMeta() instanceof Damageable meta) {
                    meta.setDamage(Math.min(damage, Math.max(0, material.getMaxDurability() - 1)));
                    item.setItemMeta(meta);
                }
            }
        }
        return item;
    }

    /** Java-serialized ItemStack (or its serialized Map form), as written by BukkitObjectOutputStream. */
    private ItemStack fromBukkitObjectStream(byte[] bytes) {
        try (BukkitObjectInputStream in =
                     new BukkitObjectInputStream(new ByteArrayInputStream(bytes))) {
            Object read = in.readObject();
            if (read instanceof ItemStack item) {
                return item;
            }
            if (read instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) map;
                return ItemStack.deserialize(typed);
            }
        } catch (IOException | ClassNotFoundException | RuntimeException ignored) {
            // Not this format.
        }
        return null;
    }

    /** Tries every text encoding in turn: YAML, base64 of either byte format, material name. */
    private ItemStack fromText(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        ItemStack yaml = fromYaml(raw);
        if (yaml != null) {
            return yaml;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(raw.trim());
            try {
                return ItemStack.deserializeBytes(decoded);
            } catch (RuntimeException ignored) {
                ItemStack stream = fromBukkitObjectStream(decoded);
                if (stream != null) {
                    return stream;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Not base64.
        }
        Material material = matchMaterial(raw);
        return material == null ? null : new ItemStack(material);
    }

    private ItemStack fromYaml(String raw) {
        if (!raw.contains(":")) {
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(raw);
        } catch (InvalidConfigurationException | RuntimeException ignored) {
            return null;
        }
        for (String key : yaml.getKeys(false)) {
            ItemStack item = yaml.getItemStack(key);
            if (item != null) {
                return item;
            }
        }
        return null;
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
