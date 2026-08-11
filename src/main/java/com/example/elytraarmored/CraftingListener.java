package com.example.elytraarmored;

import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.HashMap;
import java.util.Map;

public final class CraftingListener implements Listener {

    private static final int RESULT_SLOT = 2;

    private final ElytraArmoredPlugin plugin;
    private final ElytraArmoredItem items;

    public CraftingListener(ElytraArmoredPlugin plugin, ElytraArmoredItem items) {
        this.plugin = plugin;
        this.items = items;
    }

    // ------------------------------------------------------------------ anvil: combine

    @EventHandler(priority = EventPriority.HIGH)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        ElytraArmoredPlugin.Settings settings = plugin.settings();
        if (!settings.anvilEnabled) {
            return;
        }

        AnvilInventory inventory = event.getInventory();
        ItemStack first = inventory.getItem(0);
        ItemStack second = inventory.getItem(1);
        if (first == null || second == null) {
            return;
        }

        ItemStack chestplate = null;
        ItemStack elytra = null;
        if (ElytraArmoredItem.isChestplate(first) && ElytraArmoredItem.isElytra(second)) {
            chestplate = first;
            elytra = second;
        } else if (settings.allowReverseOrder
                && ElytraArmoredItem.isElytra(first) && ElytraArmoredItem.isChestplate(second)) {
            chestplate = second;
            elytra = first;
        }
        if (chestplate == null || items.isCombined(chestplate)) {
            return;
        }
        if (!settings.isChestplateAllowed(chestplate.getType())) {
            return;
        }

        // A viewer is needed for the permission check; anvils always have exactly one.
        for (HumanEntity viewer : event.getViewers()) {
            if (viewer instanceof Player player && !player.hasPermission("elytraarmored.craft")) {
                return;
            }
        }

        ItemStack result = items.combine(chestplate, elytra);
        if (result == null) {
            return;
        }

        // Honour a rename typed into the anvil, exactly as vanilla would.
        String rename = inventory.getRenameText();
        if (rename != null && !rename.isBlank()) {
            ItemMeta meta = result.getItemMeta();
            if (meta != null) {
                meta.setDisplayName(rename);
                result.setItemMeta(meta);
            }
        }

        event.setResult(result);
        inventory.setRepairCost(settings.anvilLevelCost);
        // Without raising the ceiling, a high cost shows as "Too Expensive" and can't be taken.
        inventory.setMaximumRepairCost(Math.max(40, settings.anvilLevelCost + 1));
    }

    // ------------------------------------------------------------------ grindstone: split

    @EventHandler(priority = EventPriority.HIGH)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        if (!plugin.settings().grindstoneEnabled) {
            return;
        }
        Inventory inventory = event.getInventory();
        ItemStack combined = findCombined(inventory);
        if (combined == null) {
            return;
        }
        // Show the chestplate as the result; the elytra is handed over when it's taken, since
        // a grindstone only has one output slot.
        ItemStack chestplate = items.extractChestplate(combined);
        if (chestplate != null) {
            event.setResult(chestplate);
        }
    }

    /**
     * Taking the grindstone result has to be done by hand: the plugin must clear the input,
     * hand over the chestplate, and additionally give back the elytra that a single output slot
     * can't represent. Vanilla's own grindstone behaviour (stripping enchantments, dropping XP)
     * is suppressed for this item by cancelling the click.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGrindstoneClick(InventoryClickEvent event) {
        if (!plugin.settings().grindstoneEnabled) {
            return;
        }
        Inventory inventory = event.getInventory();
        if (inventory.getType() != InventoryType.GRINDSTONE) {
            return;
        }
        if (event.getRawSlot() != RESULT_SLOT) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        ItemStack combined = findCombined(inventory);
        if (combined == null) {
            return;
        }
        if (!player.hasPermission("elytraarmored.craft")) {
            return;
        }

        ItemStack chestplate = items.extractChestplate(combined);
        ItemStack elytra = items.extractElytra(combined, plugin.settings().proportionalElytraWear);
        if (chestplate == null || elytra == null) {
            plugin.getLogger().warning("An armored elytra could not be split; leaving it intact.");
            return;
        }

        event.setCancelled(true);

        // Clear whichever input slot held it before handing anything back, so a failure to fit
        // in the inventory can't duplicate the item.
        for (int slot = 0; slot < RESULT_SLOT; slot++) {
            if (items.isCombined(inventory.getItem(slot))) {
                inventory.setItem(slot, null);
            }
        }
        inventory.setItem(RESULT_SLOT, null);

        giveOrDrop(player, chestplate);
        giveOrDrop(player, elytra);
        player.updateInventory();
    }

    private ItemStack findCombined(Inventory inventory) {
        for (int slot = 0; slot < RESULT_SLOT; slot++) {
            ItemStack item = inventory.getItem(slot);
            if (items.isCombined(item)) {
                return item;
            }
        }
        return null;
    }

    private void giveOrDrop(Player player, ItemStack item) {
        Map<Integer, ItemStack> leftovers = new HashMap<>(player.getInventory().addItem(item));
        for (ItemStack leftover : leftovers.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), leftover);
        }
    }
}
