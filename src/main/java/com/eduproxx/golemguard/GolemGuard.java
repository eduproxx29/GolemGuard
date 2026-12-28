package com.eduproxx.golemguard;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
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

    private NamespacedKey ownerKey, ownerNameKey, radiusKey, damageKey, followKey, blacklistKey, blockItemKey;
    private final Map<Location, UUID> blockToGolem = new HashMap<>();
    private final Map<Location, UUID> blockToLabel = new HashMap<>();
    private final Map<UUID, Location> editingBlacklist = new HashMap<>();
    private final Map<UUID, Location> openMenuBlock = new HashMap<>();
    // Guarda el objetivo PvP forzado para que el gólem no lo pierda por su IA vanilla
    private final Map<UUID, UUID> forcedTarget = new HashMap<>();

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "golem_owner");
        ownerNameKey = new NamespacedKey(this, "golem_owner_name");
        radiusKey = new NamespacedKey(this, "golem_radius");
        damageKey = new NamespacedKey(this, "golem_damage");
        followKey = new NamespacedKey(this, "golem_follow");
        blacklistKey = new NamespacedKey(this, "golem_blacklist");
        blockItemKey = new NamespacedKey(this, "golem_block_item");

        getServer().getPluginManager().registerEvents(this, this);

        // Bucle cada 1 segundo (20 ticks): Modo seguir, Blacklist y mantenimiento de objetivos PvP
        new BukkitRunnable() {
            @Override
            public void run() {
                tickGolems();
            }
        }.runTaskTimer(this, 20L, 20L);

        getLogger().info("GolemGuard 2.0 activado correctamente.");
    }

    // 1. Al construir un Iron Golem, guarda al dueño, coloca el bloque y el holograma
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
        pdc.set(damageKey, PersistentDataType.DOUBLE, 10.0);
        pdc.set(followKey, PersistentDataType.BYTE, (byte) 0);
        pdc.set(blacklistKey, PersistentDataType.STRING, "");
        // Importante: false para que la IA vanilla no bloquee el ataque a jugadores
        golem.setPlayerCreated(false);

        Block base = golem.getLocation().getBlock().getRelative(0, -1, 0);
        base.setType(Material.WAXED_COPPER_BULB);
        blockToGolem.put(base.getLocation(), golem.getUniqueId());
        spawnBlockLabel(base.getLocation(), nearest.getName());

        nearest.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem vinculado a " + nearest.getName() + "! Clic derecho en el bloque de cobre para configurarlo.");
    }

    private void spawnBlockLabel(Location blockLoc, String ownerName) {
        removeBlockLabel(blockLoc);
        Location labelLoc = blockLoc.clone().add(0.5, 1.35, 0.5);
        TextDisplay display = (TextDisplay) blockLoc.getWorld().spawnEntity(labelLoc, EntityType.TEXT_DISPLAY);
        display.setText(ChatColor.GOLD + "Gólem de " + ChatColor.WHITE + ownerName);
        display.setBillboard(Display.Billboard.CENTER);
        display.setSeeThrough(false);
        blockToLabel.put(blockLoc, display.getUniqueId());
    }

    private void removeBlockLabel(Location blockLoc) {
        UUID labelId = blockToLabel.remove(blockLoc);
        if (labelId != null) {
            Entity e = Bukkit.getEntity(labelId);
            if (e != null) e.remove();
        }
    }

    // 2. Menú de control al hacer clic derecho en el bloque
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
            player.sendMessage(ChatColor.RED + "[GolemGuard] Este bloque pertenece a " + ChatColor.YELLOW + ownerName + ChatColor.RED + ".");
            return;
        }

        event.setCancelled(true);
        openMenu(player, golem, loc);
    }

    private void openMenu(Player player, IronGolem golem, Location blockLoc) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());
        int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
        double damage = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 10.0);
        boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
        String bl = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");

        Inventory inv = Bukkit.createInventory(null, 27, ChatColor.DARK_GRAY + "Gólem de " + ownerName);

        inv.setItem(10, createItem(Material.SPYGLASS, ChatColor.AQUA + "Radio: " + radius + " bloques", ChatColor.GRAY + "Clic para cambiar (12 / 24 / 36)"));
        inv.setItem(12, createItem(Material.IRON_SWORD, ChatColor.RED + "Daño extra: " + damage, ChatColor.GRAY + "Clic para cambiar (10 / 16 / 25)"));
        inv.setItem(14, createItem(follow ? Material.LIME_DYE : Material.GRAY_DYE,
                ChatColor.YELLOW + "Modo Seguir: " + (follow ? ChatColor.GREEN + "ACTIVADO" : ChatColor.RED + "DESACTIVADO"),
                ChatColor.GRAY + "Si está activo, te sigue a todas partes"));
        inv.setItem(16, createItem(Material.PAPER, ChatColor.GOLD + "Blacklist",
                ChatColor.GRAY + (bl.isEmpty() ? "Vacía" : bl), ChatColor.YELLOW + "Clic para añadir o quitar un jugador"));
        inv.setItem(22, createItem(Material.WAXED_COPPER_BULB, ChatColor.GREEN + "Guardar Golem en Bloque",
                ChatColor.GRAY + "Dueño: " + ownerName, ChatColor.GRAY + "Recoge el gólem para llevarlo contigo"));

        openMenuBlock.put(player.getUniqueId(), blockLoc);
        player.openInventory(inv);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().getTitle().startsWith(ChatColor.DARK_GRAY + "Gólem de ")) return;
        event.setCancelled(true);

        Location blockLoc = openMenuBlock.get(player.getUniqueId());
        if (blockLoc == null) return;
        UUID golemId = blockToGolem.get(blockLoc);
        if (golemId == null || !(Bukkit.getEntity(golemId) instanceof IronGolem golem)) return;

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        int slot = event.getRawSlot();

        if (slot == 10) {
            int r = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
            pdc.set(radiusKey, PersistentDataType.INTEGER, (r == 12) ? 24 : (r == 24 ? 36 : 12));
            openMenu(player, golem, blockLoc);
        } else if (slot == 12) {
            double d = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 10.0);
            pdc.set(damageKey, PersistentDataType.DOUBLE, (d == 10.0) ? 16.0 : (d == 16.0 ? 25.0 : 10.0));
            openMenu(player, golem, blockLoc);
        } else if (slot == 14) {
            byte f = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0);
            pdc.set(followKey, PersistentDataType.BYTE, (byte) (f == 1 ? 0 : 1));
            openMenu(player, golem, blockLoc);
        } else if (slot == 16) {
            player.closeInventory();
            editingBlacklist.put(player.getUniqueId(), blockLoc);
            player.sendMessage(ChatColor.YELLOW + "[GolemGuard] Escribe el nombre del jugador para añadir/quitar de la Blacklist (o escribe 'cancelar'):");
        } else if (slot == 22) {
            player.closeInventory();
            pickupGolemBlock(player, golem, blockLoc);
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
            if (!current.isEmpty()) {
                for (String s : current.split(",")) {
                    if (!s.trim().isEmpty()) list.add(s.trim().toLowerCase());
                }
            }

            String lower = msg.toLowerCase();
            if (list.contains(lower)) {
                list.remove(lower);
                player.sendMessage(ChatColor.GREEN + "[GolemGuard] " + msg + " quitado de la Blacklist.");
            } else {
                list.add(lower);
                player.sendMessage(ChatColor.RED + "[GolemGuard] " + msg + " añadido a la Blacklist.");
            }
            pdc.set(blacklistKey, PersistentDataType.STRING, String.join(",", list));
        });
    }

    // 3. Guardar y desplegar el gólem como bloque portátil
    private void pickupGolemBlock(Player player, IronGolem golem, Location blockLoc) {
        PersistentDataContainer gpdc = golem.getPersistentDataContainer();
        String ownerName = gpdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());

        ItemStack item = createItem(Material.WAXED_COPPER_BULB, ChatColor.GOLD + "GolemGuard Portátil",
                ChatColor.YELLOW + "Dueño: " + ChatColor.WHITE + ownerName,
                ChatColor.GRAY + "Colócalo en el suelo para invocar a tu gólem.");
        ItemMeta meta = item.getItemMeta();
        PersistentDataContainer ipdc = meta.getPersistentDataContainer();
        ipdc.set(blockItemKey, PersistentDataType.BYTE, (byte) 1);
        ipdc.set(ownerNameKey, PersistentDataType.STRING, ownerName);
        ipdc.set(radiusKey, PersistentDataType.INTEGER, gpdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24));
        ipdc.set(damageKey, PersistentDataType.DOUBLE, gpdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 10.0));
        ipdc.set(followKey, PersistentDataType.BYTE, gpdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0));
        ipdc.set(blacklistKey, PersistentDataType.STRING, gpdc.getOrDefault(blacklistKey, PersistentDataType.STRING, ""));
        item.setItemMeta(meta);

        forcedTarget.remove(golem.getUniqueId());
        removeBlockLabel(blockLoc);
        blockToGolem.remove(blockLoc);
        blockLoc.getBlock().setType(Material.AIR);
        golem.remove();

        player.getInventory().addItem(item);
        player.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem guardado en tu inventario!");
    }

    @EventHandler
    public void onPlaceBlock(BlockPlaceEvent event) {
        ItemStack item = event.getItemInHand();
        if (!item.hasItemMeta()) return;
        PersistentDataContainer ipdc = item.getItemMeta().getPersistentDataContainer();
        if (!ipdc.has(blockItemKey, PersistentDataType.BYTE)) return;

        Block placed = event.getBlockPlaced();
        Player player = event.getPlayer();
        IronGolem golem = (IronGolem) placed.getWorld().spawnEntity(placed.getLocation().add(0.5, 1.0, 0.5), EntityType.IRON_GOLEM);
        golem.setPlayerCreated(false);

        PersistentDataContainer gpdc = golem.getPersistentDataContainer();
        gpdc.set(ownerKey, PersistentDataType.STRING, player.getUniqueId().toString());
        gpdc.set(ownerNameKey, PersistentDataType.STRING, player.getName());
        gpdc.set(radiusKey, PersistentDataType.INTEGER, ipdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24));
        gpdc.set(damageKey, PersistentDataType.DOUBLE, ipdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 10.0));
        gpdc.set(followKey, PersistentDataType.BYTE, ipdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0));
        gpdc.set(blacklistKey, PersistentDataType.STRING, ipdc.getOrDefault(blacklistKey, PersistentDataType.STRING, ""));

        blockToGolem.put(placed.getLocation(), golem.getUniqueId());
        spawnBlockLabel(placed.getLocation(), player.getName());
        player.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem desplegado con tu configuración!");
    }

    @EventHandler
    public void onBreakBlock(BlockBreakEvent event) {
        Location loc = event.getBlock().getLocation();
        if (!blockToGolem.containsKey(loc)) return;
        UUID golemId = blockToGolem.get(loc);
        if (Bukkit.getEntity(golemId) instanceof IronGolem golem) {
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
            String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");
            if (ownerStr != null && ownerStr.equals(event.getPlayer().getUniqueId().toString())) {
                event.setDropItems(false);
                pickupGolemBlock(event.getPlayer(), golem, loc);
            } else {
                event.setCancelled(true);
                event.getPlayer().sendMessage(ChatColor.RED + "[GolemGuard] Este bloque pertenece a " + ChatColor.YELLOW + ownerName + ChatColor.RED + ".");
            }
        }
    }

    // 4. Defensa PvP/PvE con prioridad MONITOR, daño custom y soporte para flechas
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onCombat(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof IronGolem golem && golem.getPersistentDataContainer().has(damageKey, PersistentDataType.DOUBLE)) {
            double customDmg = golem.getPersistentDataContainer().getOrDefault(damageKey, PersistentDataType.DOUBLE, 10.0);
            event.setDamage(customDmg);
            return;
        }

        LivingEntity attackerEntity = null;
        if (event.getDamager() instanceof LivingEntity le) {
            attackerEntity = le;
        } else if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof LivingEntity le) {
            attackerEntity = le;
        }

        LivingEntity target = null;
        Player owner = null;

        // Caso 1: Alguien golpeó al dueño
        if (event.getEntity() instanceof Player victim && attackerEntity != null) {
            owner = victim;
            target = attackerEntity;
        }
        // Caso 2: El dueño golpeó a alguien
        else if (attackerEntity instanceof Player attacker && event.getEntity() instanceof LivingEntity victim) {
            owner = attacker;
            target = victim;
        }

        if (owner == null || target == null || target.equals(owner)) return;
        UUID ownerId = owner.getUniqueId();

        // Ignorar si el dueño golpeó a uno de sus propios gólems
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
                    forcedTarget.put(golem.getUniqueId(), target.getUniqueId());
                    golem.setTarget(target);
                }
            }
        }
    }

    // 5. Bucle cada 1 segundo: Modo Seguir, mantener objetivo PvP y atacar Blacklist
    private void tickGolems() {
        for (World world : Bukkit.getWorlds()) {
            for (IronGolem golem : world.getEntitiesByClass(IronGolem.class)) {
                PersistentDataContainer pdc = golem.getPersistentDataContainer();
                String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
                if (ownerStr == null) continue;

                int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
                String blStr = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");

                // Modo seguir
                if (follow) {
                    Player owner = Bukkit.getPlayer(UUID.fromString(ownerStr));
                    if (owner != null && owner.isOnline() && owner.getWorld().equals(golem.getWorld())) {
                        if (golem.getLocation().distanceSquared(owner.getLocation()) > 14 * 14) {
                            golem.teleport(owner.getLocation());
                        }
                    }
                }

                // Mantener objetivo PvP forzado si sigue vivo y dentro del radio
                UUID fId = forcedTarget.get(golem.getUniqueId());
                if (fId != null) {
                    Entity fEntity = Bukkit.getEntity(fId);
                    if (fEntity instanceof LivingEntity le && !le.isDead()
                            && le.getWorld().equals(golem.getWorld())
                            && le.getLocation().distanceSquared(golem.getLocation()) <= radius * radius) {
                        if (!(le instanceof Player p) || (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
                            golem.setTarget(le);
                            continue;
                        }
                    }
                    forcedTarget.remove(golem.getUniqueId());
                }

                // Ataque automático a jugadores en Blacklist (sin importar mayúsculas)
                if (!blStr.isEmpty()) {
                    Set<String> bl = new HashSet<>();
                    for (String name : blStr.split(",")) {
                        if (!name.trim().isEmpty()) bl.add(name.trim().toLowerCase());
                    }

                    for (Entity e : golem.getNearbyEntities(radius, radius, radius)) {
                        if (e instanceof Player p && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
                            if (bl.contains(p.getName().toLowerCase())) {
                                forcedTarget.put(golem.getUniqueId(), p.getUniqueId());
                                golem.setTarget(p);
                                break;
                            }
                        }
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
