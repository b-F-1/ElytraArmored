package com.example.elytraarmored;

import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.ItemStack;

import java.util.Random;

/**
 * Makes the combined item wear at an elytra's rate rather than a chestplate's.
 *
 * <p>Minecraft has two Unbreaking formulas. Tools and most items roll {@code 1/(level+1)} to
 * consume a durability point; armor rolls {@code 0.6 + 0.4/(level+1)}. An elytra follows the
 * first, so Unbreaking III costs durability on only 25% of flight ticks. A chestplate follows
 * the second and pays on 70% — 2.8x faster for the same enchantment.
 *
 * <p>Because the combined item genuinely is a chestplate, vanilla correctly applies the armor
 * formula to it. Nothing is broken; the item simply isn't an elytra. The only lever available is
 * to intervene after vanilla's roll, and that is what this does — for every source of wear on
 * the item, so one consistent rule governs its durability rather than the rate changing
 * depending on whether the player happened to be gliding at the time.
 *
 * <p>Vanilla has already rolled the armor chance by the time this event fires, so the fix is a
 * second roll that scales the outcome down to the elytra rate: keeping a point with probability
 * {@code tool / armor} makes the combined chance exactly {@code tool}.
 */
public final class DurabilityListener implements Listener {

    private final ElytraArmoredPlugin plugin;
    private final ElytraArmoredItem items;
    private final Random random = new Random();

    public DurabilityListener(ElytraArmoredPlugin plugin, ElytraArmoredItem items) {
        this.plugin = plugin;
        this.items = items;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        if (!plugin.settings().toolUnbreakingFormula) {
            return;
        }
        ItemStack item = event.getItem();
        if (!items.isCombined(item)) {
            return;
        }

        int level = item.getEnchantmentLevel(Enchantment.UNBREAKING);
        if (level <= 0) {
            return; // both formulas agree when there's no Unbreaking
        }

        double armorChance = 0.6D + 0.4D / (level + 1.0D);
        double toolChance = 1.0D / (level + 1.0D);
        double keepProbability = toolChance / armorChance;

        int original = event.getDamage();
        int adjusted = 0;
        for (int i = 0; i < original; i++) {
            if (random.nextDouble() < keepProbability) {
                adjusted++;
            }
        }

        if (plugin.settings().debug) {
            plugin.getLogger().info("[debug] wear " + original + " -> " + adjusted
                    + " (unbreaking " + level + ", keep " + String.format("%.3f", keepProbability)
                    + ", " + event.getPlayer().getName() + ")");
        }

        if (adjusted <= 0) {
            event.setCancelled(true);
            return;
        }
        event.setDamage(adjusted);
    }
}
