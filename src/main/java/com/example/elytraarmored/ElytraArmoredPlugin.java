package com.example.elytraarmored;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Combine a chestplate and an elytra on an anvil; split them again on a grindstone.
 * The combined item keeps the chestplate's appearance, so armor trims stay visible.
 */
public final class ElytraArmoredPlugin extends JavaPlugin {

    private Settings settings;
    private ElytraArmoredItem items;
    private LegacyCompat legacy;
    private DropCraftListener dropCraft;
    private List<LegacyCompat.Rule> rules = new ArrayList<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();

        if (isFolia()) {
            getLogger().severe("ElytraArmored does not support Folia. Disabling.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (!gliderComponentAvailable()) {
            getLogger().severe("This server does not provide Paper's data component API, which "
                    + "this plugin needs to attach the glider component. Disabling.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        settings = Settings.from(getConfig());
        items = new ElytraArmoredItem(this);
        rules = LegacyCompat.loadRules(this);
        legacy = new LegacyCompat(this, items);
        getServer().getPluginManager().registerEvents(new CraftingListener(this, items), this);
        getServer().getPluginManager().registerEvents(new LegacyListener(this), this);

        dropCraft = new DropCraftListener(this, items);
        getServer().getPluginManager().registerEvents(dropCraft, this);
        dropCraft.start();

        if (!rules.isEmpty()) {
            getLogger().info("Loaded " + rules.size() + " compatibility rule(s) for other "
                    + "armored elytra implementations.");
        }

        getLogger().info("ElytraArmored enabled (anvil: " + settings.anvilEnabled
                + ", grindstone: " + settings.grindstoneEnabled + ").");
    }

    @Override
    public void onDisable() {
        if (dropCraft != null) {
            dropCraft.stop();
        }
    }

    public Settings settings() {
        return settings;
    }

    public ElytraArmoredItem items() {
        return items;
    }

    public LegacyCompat legacy() {
        return legacy;
    }

    public List<LegacyCompat.Rule> rules() {
        return rules;
    }

    /**
     * Converts every foreign armored elytra in a player's inventory (including the equipped
     * chest slot, where one is most likely to be).
     *
     * @return how many were converted
     */
    public int convertInventory(Player player) {
        int converted = 0;
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            LegacyCompat.Rule rule = legacy.match(item);
            if (rule == null) {
                continue;
            }
            ItemStack replacement = legacy.convert(item, rule);
            if (replacement != null) {
                player.getInventory().setItem(slot, replacement);
                converted++;
            }
        }
        if (converted > 0) {
            player.updateInventory();
        }
        return converted;
    }

    private boolean isFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    /** The whole approach rests on this component; check for it rather than fail obscurely. */
    private boolean gliderComponentAvailable() {
        try {
            Class.forName("io.papermc.paper.datacomponent.DataComponentTypes");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            settings = Settings.from(getConfig());
            rules = LegacyCompat.loadRules(this);
            if (dropCraft != null) {
                dropCraft.start();
            }
            sender.sendMessage(Component.text("ElytraArmored config reloaded ("
                    + rules.size() + " compatibility rule(s)).", NamedTextColor.GREEN));
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("info")) {
            sender.sendMessage(Component.text("Anvil combining: " + settings.anvilEnabled
                    + " (cost " + settings.anvilLevelCost + " levels)", NamedTextColor.GRAY));
            sender.sendMessage(Component.text("Grindstone splitting: " + settings.grindstoneEnabled,
                    NamedTextColor.GRAY));
            sender.sendMessage(Component.text("Elytra wear on split: "
                    + (settings.proportionalElytraWear ? "proportional" : "preserved"),
                    NamedTextColor.GRAY));
            sender.sendMessage(Component.text("Drop on anvil: " + settings.dropAnvilCombine
                    + ", drop on grindstone: " + settings.dropGrindstoneSplit, NamedTextColor.GRAY));
            sender.sendMessage(Component.text("Lore line: "
                    + (settings.loreEnabled ? "'" + settings.loreText + "'" : "disabled"),
                    NamedTextColor.GRAY));
            sender.sendMessage(Component.text("Allowed chestplates: "
                    + (settings.allowedChestplates.isEmpty() ? "all"
                            : String.join(", ", settings.allowedChestplates)), NamedTextColor.GRAY));
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("inspect")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(Component.text("Only a player can inspect a held item.",
                        NamedTextColor.RED));
                return true;
            }
            ItemStack held = player.getInventory().getItemInMainHand();
            sender.sendMessage(Component.text("Held item:", NamedTextColor.AQUA));
            for (String line : legacy.inspect(held)) {
                sender.sendMessage(Component.text("  " + line, NamedTextColor.GRAY));
            }
            LegacyCompat.Rule rule = legacy.match(held);
            sender.sendMessage(Component.text("matched rule: "
                    + (rule == null ? "<none>" : rule.name()),
                    rule == null ? NamedTextColor.YELLOW : NamedTextColor.GREEN));
            return true;
        }

        if (args.length >= 1 && args[0].equalsIgnoreCase("convert")) {
            if (args.length >= 2 && args[1].equalsIgnoreCase("all")) {
                int total = 0;
                int players = 0;
                for (Player online : getServer().getOnlinePlayers()) {
                    int count = convertInventory(online);
                    if (count > 0) {
                        players++;
                        total += count;
                    }
                }
                sender.sendMessage(Component.text("Converted " + total + " item(s) across "
                        + players + " player(s).", NamedTextColor.GREEN));
                return true;
            }
            Player target = sender instanceof Player self ? self : null;
            if (args.length >= 2) {
                target = getServer().getPlayerExact(args[1]);
            }
            if (target == null) {
                sender.sendMessage(Component.text("Specify an online player, or 'all'.",
                        NamedTextColor.RED));
                return true;
            }
            int count = convertInventory(target);
            sender.sendMessage(Component.text("Converted " + count + " item(s) for "
                    + target.getName() + ".", NamedTextColor.GREEN));
            return true;
        }

        sender.sendMessage(Component.text("/" + label + " reload | info", NamedTextColor.GRAY));
        sender.sendMessage(Component.text("/" + label + " inspect", NamedTextColor.GRAY));
        sender.sendMessage(Component.text("/" + label + " convert [player|all]", NamedTextColor.GRAY));
        return true;
    }

    /** Immutable snapshot of config.yml. */
    public static final class Settings {
        public final boolean anvilEnabled;
        public final int anvilLevelCost;
        public final boolean allowReverseOrder;

        public final boolean grindstoneEnabled;
        public final boolean proportionalElytraWear;

        /** Lower-case material names; empty means every chestplate is allowed. */
        public final Set<String> allowedChestplates;

        public final boolean dropAnvilCombine;
        public final boolean dropGrindstoneSplit;
        public final long dropCheckIntervalTicks;
        public final boolean dropSound;
        public final boolean dropParticles;

        public final boolean convertOnJoin;
        public final boolean convertOnClick;

        public final boolean loreEnabled;
        public final String loreText;
        public final TextColor loreColor;

        private Settings(FileConfiguration c) {
            anvilEnabled = c.getBoolean("anvil.enabled", true);
            anvilLevelCost = Math.max(0, c.getInt("anvil.level-cost", 4));
            allowReverseOrder = c.getBoolean("anvil.allow-reverse-order", true);

            grindstoneEnabled = c.getBoolean("grindstone.enabled", true);
            proportionalElytraWear = "proportional".equalsIgnoreCase(
                    c.getString("grindstone.elytra-durability", "preserved"));

            Set<String> allowed = new HashSet<>();
            for (String name : c.getStringList("allowed-chestplates")) {
                allowed.add(name.toLowerCase(Locale.ROOT));
            }
            allowedChestplates = allowed;

            dropAnvilCombine = c.getBoolean("drop.anvil-combine", true);
            dropGrindstoneSplit = c.getBoolean("drop.grindstone-split", true);
            dropCheckIntervalTicks = Math.max(1L, c.getLong("drop.check-interval-ticks", 5L));
            dropSound = c.getBoolean("drop.sound", true);
            dropParticles = c.getBoolean("drop.particles", true);

            convertOnJoin = c.getBoolean("compatibility.convert-on-join", true);
            convertOnClick = c.getBoolean("compatibility.convert-on-click", true);

            loreEnabled = c.getBoolean("lore.enabled", true);
            loreText = c.getString("lore.text", "Elytra Installed");

            String colourName = c.getString("lore.color", "gold");
            NamedTextColor named = NamedTextColor.NAMES.value(
                    colourName == null ? "gold" : colourName.toLowerCase(Locale.ROOT));
            if (named == null) {
                // Fall back rather than refuse to load; a typo shouldn't disable the plugin.
                named = NamedTextColor.GOLD;
            }
            loreColor = named;
        }

        public boolean isChestplateAllowed(Material material) {
            return allowedChestplates.isEmpty()
                    || allowedChestplates.contains(material.name().toLowerCase(Locale.ROOT));
        }

        static Settings from(FileConfiguration config) {
            return new Settings(config);
        }
    }
}
