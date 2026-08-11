package com.example.elytraarmored;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The drop-on-block workflow: throw a chestplate and an elytra onto an anvil and they merge
 * with a clang and a puff of flame; throw the result onto a grindstone and it comes apart
 * again. This mirrors how Teak's Tweaks does it, and runs alongside the anvil and grindstone
 * GUIs rather than replacing them.
 *
 * <p>Rather than scanning every item entity on the server, candidates are registered as they
 * spawn and only that short list is polled — so the cost is proportional to the number of
 * loose elytras and chestplates, which is normally zero.
 */
public final class DropCraftListener implements Listener {

    private final ElytraArmoredPlugin plugin;
    private final ElytraArmoredItem items;

    /**
     * Item entities worth watching: loose elytras, chestplates, and combined items. Entity
     * references are held directly rather than looked up by UUID each tick, which would mean
     * scanning every item in every world.
     */
    private final Map<UUID, Item> watched = new LinkedHashMap<>();
    /** Guards against a pair being processed twice before the entities are removed. */
    private final Set<UUID> consumed = new HashSet<>();

    private BukkitTask task;

    public DropCraftListener(ElytraArmoredPlugin plugin, ElytraArmoredItem items) {
        this.plugin = plugin;
        this.items = items;
    }

    public void start() {
        stop();
        long interval = Math.max(1L, plugin.settings().dropCheckIntervalTicks);
        task = new BukkitRunnable() {
            @Override
            public void run() {
                tick();
            }
        }.runTaskTimer(plugin, interval, interval);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        watched.clear();
        consumed.clear();
    }

    @EventHandler
    public void onItemSpawn(ItemSpawnEvent event) {
        if (!plugin.settings().dropAnvilCombine && !plugin.settings().dropGrindstoneSplit) {
            return;
        }
        ItemStack stack = event.getEntity().getItemStack();
        if (ElytraArmoredItem.isElytra(stack) || ElytraArmoredItem.isChestplate(stack)) {
            watched.put(event.getEntity().getUniqueId(), event.getEntity());
        }
    }

    private void tick() {
        if (watched.isEmpty()) {
            return;
        }
        // Copy, because handling a merge removes entries from the live map.
        for (Map.Entry<UUID, Item> entry : new ArrayList<>(watched.entrySet())) {
            UUID id = entry.getKey();
            if (consumed.contains(id)) {
                continue;
            }
            Item item = entry.getValue();
            if (item == null || !item.isValid()) {
                // Picked up, despawned, or destroyed; stop tracking it.
                watched.remove(id);
                consumed.remove(id);
                continue;
            }
            // Only act once it has settled, so items still in the air don't trigger early.
            if (!item.isOnGround()) {
                continue;
            }
            Block block = supportingBlock(item);
            if (block == null) {
                continue;
            }
            if (isAnvil(block.getType())) {
                tryCombine(item, block);
            } else if (block.getType() == Material.GRINDSTONE) {
                trySplit(item, block);
            }
        }
    }

    /** The block the item is resting on: either its own block or the one beneath it. */
    private Block supportingBlock(Item item) {
        Block here = item.getLocation().getBlock();
        if (isAnvil(here.getType()) || here.getType() == Material.GRINDSTONE) {
            return here;
        }
        Block below = here.getRelative(BlockFace.DOWN);
        if (isAnvil(below.getType()) || below.getType() == Material.GRINDSTONE) {
            return below;
        }
        return null;
    }

    private static boolean isAnvil(Material material) {
        // Covers ANVIL, CHIPPED_ANVIL and DAMAGED_ANVIL without naming each.
        return material.name().endsWith("ANVIL");
    }

    // ------------------------------------------------------------------ anvil

    private void tryCombine(Item item, Block anvil) {
        if (!plugin.settings().dropAnvilCombine) {
            return;
        }
        ItemStack stack = item.getItemStack();
        if (items.isCombined(stack)) {
            return; // already done; don't re-merge
        }

        boolean holdingChestplate = ElytraArmoredItem.isChestplate(stack);
        boolean holdingElytra = ElytraArmoredItem.isElytra(stack);
        if (!holdingChestplate && !holdingElytra) {
            return;
        }
        if (holdingChestplate && !plugin.settings().isChestplateAllowed(stack.getType())) {
            return;
        }

        // Find the other half resting on the same anvil.
        for (Item partner : nearbyItems(item)) {
            if (consumed.contains(partner.getUniqueId())) {
                continue;
            }
            Block partnerBlock = supportingBlock(partner);
            if (partnerBlock == null || !partnerBlock.equals(anvil)) {
                continue;
            }
            ItemStack other = partner.getItemStack();
            if (items.isCombined(other)) {
                continue;
            }

            ItemStack chestplate = holdingChestplate ? stack : other;
            ItemStack elytra = holdingChestplate ? other : stack;
            if (!ElytraArmoredItem.isChestplate(chestplate) || !ElytraArmoredItem.isElytra(elytra)) {
                continue;
            }
            if (!plugin.settings().isChestplateAllowed(chestplate.getType())) {
                continue;
            }

            ItemStack result = items.combine(chestplate, elytra);
            if (result == null) {
                continue;
            }

            consume(item);
            consume(partner);
            dropResult(anvil, result);
            effects(anvil, Sound.BLOCK_ANVIL_USE);
            return;
        }
    }

    // ------------------------------------------------------------------ grindstone

    private void trySplit(Item item, Block grindstone) {
        if (!plugin.settings().dropGrindstoneSplit) {
            return;
        }
        ItemStack stack = item.getItemStack();
        if (!items.isCombined(stack)) {
            return;
        }

        ItemStack chestplate = items.extractChestplate(stack);
        ItemStack elytra = items.extractElytra(stack, plugin.settings().proportionalElytraWear);
        if (chestplate == null || elytra == null) {
            return;
        }

        consume(item);
        dropResult(grindstone, chestplate);
        dropResult(grindstone, elytra);
        effects(grindstone, Sound.BLOCK_GRINDSTONE_USE);
    }

    // ------------------------------------------------------------------ shared

    private List<Item> nearbyItems(Item item) {
        List<Item> found = new ArrayList<>();
        for (org.bukkit.entity.Entity entity : item.getNearbyEntities(1.5D, 1.5D, 1.5D)) {
            if (entity instanceof Item other && other.isValid()) {
                found.add(other);
            }
        }
        return found;
    }

    /** Removes an item entity and remembers it, so the same pair can't merge twice. */
    private void consume(Item item) {
        consumed.add(item.getUniqueId());
        watched.remove(item.getUniqueId());
        item.remove();
    }

    private void dropResult(Block block, ItemStack stack) {
        Location location = block.getLocation().add(0.5D, 1.1D, 0.5D);
        Item dropped = block.getWorld().dropItem(location, stack);
        // Settle it on the block instead of scattering, so the result stays where you left it.
        dropped.setVelocity(new Vector(0.0D, 0.05D, 0.0D));
        watched.put(dropped.getUniqueId(), dropped);
    }

    private void effects(Block block, Sound sound) {
        World world = block.getWorld();
        Location centre = block.getLocation().add(0.5D, 1.0D, 0.5D);
        if (plugin.settings().dropSound) {
            world.playSound(centre, sound, 1.0F, 1.0F);
        }
        if (plugin.settings().dropParticles) {
            world.spawnParticle(Particle.FLAME, centre, 25, 0.3D, 0.2D, 0.3D, 0.02D);
        }
    }
}
