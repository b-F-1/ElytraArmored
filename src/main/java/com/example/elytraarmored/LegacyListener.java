package com.example.elytraarmored;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Converts foreign armored elytras as they turn up, so players don't have to run a command or
 * even know that anything changed.
 */
public final class LegacyListener implements Listener {

    private final ElytraArmoredPlugin plugin;

    public LegacyListener(ElytraArmoredPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * The main path: someone logs in wearing an item made by a plugin that's now switched off.
     * Doing it at join means their gear works before they notice it didn't.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!plugin.settings().convertOnJoin || plugin.rules().isEmpty()) {
            return;
        }
        int converted = plugin.convertInventory(event.getPlayer());
        if (converted > 0) {
            plugin.getLogger().info("Converted " + converted + " legacy armored elytra(s) for "
                    + event.getPlayer().getName() + ".");
        }
    }

    /**
     * Catches items that arrive after login — out of a shulker box, an ender chest, a trade, or
     * a chest that hadn't been opened yet.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!plugin.settings().convertOnClick || plugin.rules().isEmpty()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        ItemStack clicked = event.getCurrentItem();
        LegacyCompat.Rule rule = plugin.legacy().match(clicked);
        if (rule == null) {
            return;
        }
        ItemStack replacement = plugin.legacy().convert(clicked, rule);
        if (replacement != null) {
            event.setCurrentItem(replacement);
            player.updateInventory();
        }
    }
}
