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
        getServer().getPluginManager().registerEvents(new LegacyListener(this), this);

        getServer().getPluginManager().registerEvents(new DurabilityListener(this, items), this);

        dropCraft = new DropCraftListener(this, items);
        getServer().getPluginManager().registerEvents(dropCraft, this);
        dropCraft.start();

        if (rules.isEmpty()) {
            getLogger().warning("No compatibility rules are configured, so legacy armored "
                    + "elytras from other plugins will NOT be converted.");
            getLogger().warning("Note that config.yml is never overwritten on update. If you "
                    + "installed this plugin before the rules existed, your config still has "
                    + "an empty 'compatibility.rules' section -- delete config.yml and restart "
                    + "to regenerate it, or copy the rules block from the README.");
        } else {
            getLogger().info("Loaded " + rules.size() + " compatibility rule(s): " + ruleNames());
        }

        getLogger().info("ElytraArmored enabled (combine on anvil: " + settings.dropAnvilCombine
                + ", split on grindstone: " + settings.dropGrindstoneSplit + ").");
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

    private String ruleNames() {
        List<String> names = new ArrayList<>();
        for (LegacyCompat.Rule rule : rules) {
            names.add(rule.name());
        }
        return String.join(", ", names);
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
            sender.sendMessage(Component.text("Unbreaking formula: "
                    + (settings.toolUnbreakingFormula ? "tool/elytra" : "armor (vanilla chestplate)"),
                    NamedTextColor.GRAY));
            sender.sendMessage(Component.text("Elytra wear on split: "
                    + (settings.proportionalElytraWear ? "proportional" : "preserved"),
                    NamedTextColor.GRAY));
            sender.sendMessage(Component.text("Combine on anvil: " + settings.dropAnvilCombine
                    + ", split on grindstone: " + settings.dropGrindstoneSplit, NamedTextColor.GRAY));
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
                    + target.getName() + ".", count > 0 ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
            if (count == 0) {
                sender.sendMessage(Component.text(rules.isEmpty()
                        ? "No compatibility rules are loaded. Check config.yml -- it is not "
                                + "overwritten on update, so it may predate the rules."
                        : rules.size() + " rule(s) loaded but nothing matched. Hold the item and "
                                + "run /" + label + " inspect to see why.", NamedTextColor.YELLOW));
            }
            return true;
        }

        sender.sendMessage(Component.text("/" + label + " reload | info", NamedTextColor.GRAY));
        sender.sendMessage(Component.text("/" + label + " inspect", NamedTextColor.GRAY));
        sender.sendMessage(Component.text("/" + label + " convert [player|all]", NamedTextColor.GRAY));
        return true;
    }

    /**
     * Without this, Bukkit's default completer suggests online player names for every argument,
     * which is why the console was autofilling usernames.
     */
    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                      @NotNull String alias, @NotNull String[] args) {
        if (args.length == 1) {
            return prefixed(args[0], List.of("reload", "info", "inspect", "convert"));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("convert")) {
            List<String> options = new ArrayList<>();
            options.add("all");
            for (Player online : getServer().getOnlinePlayers()) {
                options.add(online.getName());
            }
            return prefixed(args[1], options);
        }
        // Explicitly empty rather than null: returning null hands control back to the default
        // completer, which is the behaviour being fixed here.
        return List.of();
    }

    private static List<String> prefixed(String input, List<String> candidates) {
        String lower = input.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(candidate);
            }
        }
        return out;
    }

    /** Immutable snapshot of config.yml. */
    public static final class Settings {
        public final boolean proportionalElytraWear;

        /** Lower-case material names; empty means every chestplate is allowed. */
        public final Set<String> allowedChestplates;

        /** Use the elytra/tool Unbreaking formula on combined items instead of the armor one. */
        public final boolean toolUnbreakingFormula;

        public final boolean dropAnvilCombine;
        public final boolean dropGrindstoneSplit;
        public final long dropCheckIntervalTicks;
        public final boolean dropSound;
        public final boolean dropParticles;

        public final boolean convertOnJoin;
        public final boolean convertOnClick;

        /** Verbose logging: durability rolls, conversions, decode results. */
        public final boolean debug;

        public final boolean loreEnabled;
        public final String loreText;
        public final TextColor loreColor;

        private Settings(FileConfiguration c) {
            // Falls back to the old grindstone.* key so an existing config keeps its setting.
            proportionalElytraWear = "proportional".equalsIgnoreCase(
                    c.getString("drop.elytra-durability",
                            c.getString("grindstone.elytra-durability", "preserved")));

            Set<String> allowed = new HashSet<>();
            for (String name : c.getStringList("allowed-chestplates")) {
                allowed.add(name.toLowerCase(Locale.ROOT));
            }
            allowedChestplates = allowed;

            toolUnbreakingFormula = c.getBoolean("durability.tool-unbreaking-formula", true);

            dropAnvilCombine = c.getBoolean("drop.anvil-combine", true);
            dropGrindstoneSplit = c.getBoolean("drop.grindstone-split", true);
            dropCheckIntervalTicks = Math.max(1L, c.getLong("drop.check-interval-ticks", 5L));
            dropSound = c.getBoolean("drop.sound", true);
            dropParticles = c.getBoolean("drop.particles", true);

            convertOnJoin = c.getBoolean("compatibility.convert-on-join", true);
            convertOnClick = c.getBoolean("compatibility.convert-on-click", true);

            debug = c.getBoolean("debug", false);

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
