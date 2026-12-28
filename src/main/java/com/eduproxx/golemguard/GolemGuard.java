package com.eduproxx.golemguard;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;

public class GolemGuard extends JavaPlugin implements Listener {

    private NamespacedKey ownerKey, ownerNameKey, radiusKey, blacklistKey;
    private final Map<Location, UUID> blockToGolem = new HashMap<>();
    private final Map<UUID, Location> editingBlacklist = new HashMap<>();
    private final Map<UUID, Location> openMenuBlock = new HashMap<>();

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "golem_owner");
        ownerNameKey = new NamespacedKey(this, "golem_owner_name");
        radiusKey = new NamespacedKey(this, "golem_radius");
        blacklistKey = new NamespacedKey(this, "golem_blacklist");

        getServer().getPluginManager().registerEvents(this, this);

        // Revisa cada 2 segundos si hay jugadores en la Blacklist dentro del radio
        new BukkitRunnable() {
            @Override
            public void run() {
                tickBlacklist();
            }
        }.runTaskTimer(this, 40L, 40L);

        getLogger().info("GolemGuard 1.1 activado correctamente.");
    }

    // 1. Al crear un Iron Golem, guarda al dueño y coloca el bloque panel de control debajo
    @EventHandler
    public void onGolemSpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof IronGolem golem)) return;
        if (golem.getPersistentDataContainer().has(ownerKey, PersistentDataType.STRING)) return;

        Player nearest = golem.getWorld().getPlayers().stream()
                .filter(p -> p.getLocation().distanceSquared(golem.getLocation()) <= 64)
                .min(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(golem.getLocation())))
                .orElse(null);

        if (nearest == null) return;

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        pdc.set(ownerKey, PersistentDataType.STRING, nearest.getUniqueId().toString());
        pdc.set(ownerNameKey, PersistentDataType.STRING, nearest.getName());
        pdc.set(radiusKey, PersistentDataType.INTEGER, 24);
        pdc.set(blacklistKey, PersistentDataType.STRING, "");
        golem.setPlayerCreated(true);

        Block base = golem.getLocation().getBlock().getRelative(0, -1, 0);
        base.setType(Material.WAXED_COPPER_BULB);
        blockToGolem.put(base.getLocation(), golem.getUniqueId());

        nearest.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem vinculado a " + nearest.getName() + "! Clic derecho en el bloque de cobre debajo para configurar Radio y Blacklist.");
    }

    // 2. Clic derecho en el bloque panel de control
    @EventHandler
    public void onBlockInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Block block = event.getClickedBlock();
        if (block.getType() != Material.WAXED_COPPER_BULB) return;

        Location loc = block.getLocation();
        UUID golemId = blockToGolem.get(loc);
        if (golemId == null) return;

        Entity entity = Bukkit.getEntity(golemId);
        if (!(entity instanceof IronGolem golem)) return;

        Player player = event.getPlayer();
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");

        if (ownerStr == null || !ownerStr.equals(player.getUniqueId().toString())) {
            player.sendMessage(ChatColor.RED + "[GolemGuard] Este panel pertenece a " + ChatColor.YELLOW + ownerName + ChatColor.RED + ".");
            return;
        }

        event.setCancelled(true);
        openMenu(player, golem, loc);
    }

    private void openMenu(Player player, IronGolem golem, Location blockLoc) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());
        int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
        String bl = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");

        Inventory inv = Bukkit.createInventory(null, 27, ChatColor.DARK_GRAY + "Panel: " + ownerName);

        inv.setItem(11, createItem(Material.SPYGLASS, ChatColor.AQUA + "Radio: " + radius + " bloques",
                ChatColor.GRAY + "Clic para cambiar (12 / 24 / 36)"));
        inv.setItem(15, createItem(Material.PAPER, ChatColor.GOLD + "Blacklist",
                ChatColor.GRAY + (bl.isEmpty() ? "Vacía" : bl),
                ChatColor.YELLOW + "Clic para añadir o quitar un jugador"));

        openMenuBlock.put(player.getUniqueId(), blockLoc);
        player.openInventory(inv);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().getTitle().startsWith(ChatColor.DARK_GRAY + "Panel: ")) return;
        event.setCancelled(true);

        Location blockLoc = openMenuBlock.get(player.getUniqueId());
        if (blockLoc == null) return;
        UUID golemId = blockToGolem.get(blockLoc);
        if (golemId == null || !(Bukkit.getEntity(golemId) instanceof IronGolem golem)) return;

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        int slot = event.getRawSlot();

        if (slot == 11) {
            int r = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
            int next = (r == 12) ? 24 : (r == 24 ? 36 : 12);
            pdc.set(radiusKey, PersistentDataType.INTEGER, next);
            openMenu(player, golem, blockLoc);
        } else if (slot == 15) {
            player.closeInventory();
            editingBlacklist.put(player.getUniqueId(), blockLoc);
            player.sendMessage(ChatColor.YELLOW + "[GolemGuard] Escribe el nombre del jugador para añadir/quitar de la Blacklist (o escribe 'cancelar'):");
        }
    }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        if (!editingBlacklist.containsKey(player.getUniqueId())) return;
        event.setCancelled(true);

        Location blockLoc = editingBlacklist.remove(player.getUniqueId());
        String msg = event.getMessage().trim();
        if (msg.equalsIgnoreCase("cancelar")) {
            player.sendMessage(ChatColor.GRAY + "[GolemGuard] Cancelado.");
            return;
        }

        Bukkit.getScheduler().runTask(this, () -> {
            UUID golemId = blockToGolem.get(blockLoc);
            if (golemId == null || !(Bukkit.getEntity(golemId) instanceof IronGolem golem)) return;
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            String current = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");
            Set<String> list = new LinkedHashSet<>();
            if (!current.isEmpty()) list.addAll(Arrays.asList(current.split(",")));

            if (list.contains(msg)) {
                list.remove(msg);
                player.sendMessage(ChatColor.GREEN + "[GolemGuard] " + msg + " quitado de la Blacklist.");
            } else {
                list.add(msg);
                player.sendMessage(ChatColor.RED + "[GolemGuard] " + msg + " añadido a la Blacklist.");
            }
            pdc.set(blacklistKey, PersistentDataType.STRING, String.join(",", list));
        });
    }

    // Evita que otros jugadores rompan tu panel de control
    @EventHandler
    public void onBreakBlock(BlockBreakEvent event) {
        Location loc = event.getBlock().getLocation();
        if (!blockToGolem.containsKey(loc)) return;
        UUID golemId = blockToGolem.get(loc);
        if (Bukkit.getEntity(golemId) instanceof IronGolem golem) {
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
            String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");
            if (ownerStr == null || !ownerStr.equals(event.getPlayer().getUniqueId().toString())) {
                event.setCancelled(true);
                event.getPlayer().sendMessage(ChatColor.RED + "[GolemGuard] Este panel pertenece a " + ChatColor.YELLOW + ownerName + ChatColor.RED + ".");
            } else {
                blockToGolem.remove(loc);
            }
        }
    }

    // 3. Defensa PvP/PvE con soporte para proyectiles y sin atacarse a sí mismo
    @EventHandler
    public void onCombat(EntityDamageByEntityEvent event) {
        LivingEntity attackerEntity = null;
        if (event.getDamager() instanceof LivingEntity le) {
            attackerEntity = le;
        } else if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof LivingEntity le) {
            attackerEntity = le;
        }

        LivingEntity target = null;
        Player owner = null;

        if (event.getEntity() instanceof Player victim && attackerEntity != null) {
            owner = victim;
            target = attackerEntity;
        } else if (attackerEntity instanceof Player attacker && event.getEntity() instanceof LivingEntity victim) {
            owner = attacker;
            target = victim;
        }

        if (owner == null || target == null || target.equals(owner)) return;
        UUID ownerId = owner.getUniqueId();

        if (target instanceof IronGolem targetGolem) {
            String targetOwner = targetGolem.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
            if (targetOwner != null && targetOwner.equals(ownerId.toString())) return;
        }

        for (IronGolem golem : owner.getWorld().getEntitiesByClass(IronGolem.class)) {
            if (golem.equals(target)) continue;
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            String savedOwner = pdc.get(ownerKey, PersistentDataType.STRING);
            if (savedOwner != null && savedOwner.equals(ownerId.toString())) {
                int r = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                if (golem.getLocation().distanceSquared(owner.getLocation()) <= r * r) {
                    golem.setTarget(target);
                }
            }
        }
    }

    // 4. Ataca automáticamente a jugadores en la Blacklist
    private void tickBlacklist() {
        for (World world : Bukkit.getWorlds()) {
            for (IronGolem golem : world.getEntitiesByClass(IronGolem.class)) {
                PersistentDataContainer pdc = golem.getPersistentDataContainer();
                if (!pdc.has(ownerKey, PersistentDataType.STRING)) continue;
                String blStr = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");
                if (blStr.isEmpty() || golem.getTarget() != null) continue;

                int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                Set<String> bl = new HashSet<>(Arrays.asList(blStr.split(",")));
                for (Entity e : golem.getNearbyEntities(radius, radius, radius)) {
                    if (e instanceof Player p && bl.contains(p.getName())) {
                        golem.setTarget(p);
                        break;
                    }
                }
            }
        }
    }

    private ItemStack createItem(Material mat, String name, String... lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(Arrays.asList(lore));
        item.setItemMeta(meta);
        return item;
    }
}
