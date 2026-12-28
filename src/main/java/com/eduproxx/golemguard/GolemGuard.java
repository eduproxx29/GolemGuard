package com.eduproxx.golemguard;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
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
import org.bukkit.util.Vector;
import java.util.Iterator;

import java.util.*;

public class GolemGuard extends JavaPlugin implements Listener {

    private NamespacedKey ownerKey, ownerNameKey, radiusKey, damageKey, bonusDamageKey, maxHealthKey, arrowsKey, followKey, blacklistKey, blockItemKey;

    private final Map<Location, UUID> blockToGolem = new HashMap<>();
    private final Map<UUID, Location> golemToBlock = new HashMap<>();
    private final Map<Location, UUID> blockToLabel = new HashMap<>();
    private final Map<UUID, Location> editingBlacklist = new HashMap<>();
    private final Map<UUID, Location> openMenuBlock = new HashMap<>();
    private final Map<UUID, UUID> forcedTarget = new HashMap<>();
    private final Map<UUID, Integer> arrowCooldown = new HashMap<>();
    private final Map<Location, RespawnData> pendingRespawns = new HashMap<>();

    private record RespawnData(String ownerId, String ownerName, int radius, double baseDamage, double bonusDamage,
                               double maxHealth, int arrows, byte follow, String blacklist, int secondsLeft) {}

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "golem_owner");
        ownerNameKey = new NamespacedKey(this, "golem_owner_name");
        radiusKey = new NamespacedKey(this, "golem_radius");
        damageKey = new NamespacedKey(this, "golem_damage");
        bonusDamageKey = new NamespacedKey(this, "golem_bonus_damage");
        maxHealthKey = new NamespacedKey(this, "golem_max_health");
        arrowsKey = new NamespacedKey(this, "golem_arrows");
        followKey = new NamespacedKey(this, "golem_follow");
        blacklistKey = new NamespacedKey(this, "golem_blacklist");
        blockItemKey = new NamespacedKey(this, "golem_block_item");

        getServer().getPluginManager().registerEvents(this, this);

        new BukkitRunnable() {
            @Override
            public void run() {
                tickGolems();
                tickRespawns();
            }
        }.runTaskTimer(this, 20L, 20L);

        getLogger().info("GolemGuard 3.0 (Equilibrado + Respawn + Mejoras) activado.");
    }

    // 1. Al crear un Iron Golem, guarda al dueño y coloca el bloque con holograma
    @EventHandler
    public void onGolemSpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof IronGolem golem)) return;
        if (golem.getPersistentDataContainer().has(ownerKey, PersistentDataType.STRING)) return;

        Player nearest = golem.getWorld().getPlayers().stream()
                .filter(p -> p.getLocation().distanceSquared(golem.getLocation()) <= 64)
                .min(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(golem.getLocation())))
                .orElse(null);

        if (nearest == null) return;

        initGolemData(golem, nearest.getUniqueId().toString(), nearest.getName(), 24, 8.0, 0.0, 100.0, 0, (byte) 0, "");
        Block base = golem.getLocation().getBlock().getRelative(0, -1, 0);
        base.setType(Material.WAXED_COPPER_BULB);
        linkGolemToBlock(golem, base.getLocation(), nearest.getName());

        nearest.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem vinculado a " + nearest.getName() + "! Clic derecho en el bloque para configurar y mejorar.");
    }

    private void initGolemData(IronGolem golem, String ownerId, String ownerName, int radius, double baseDamage,
                               double bonusDamage, double maxHealth, int arrows, byte follow, String blacklist) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        pdc.set(ownerKey, PersistentDataType.STRING, ownerId);
        pdc.set(ownerNameKey, PersistentDataType.STRING, ownerName);
        pdc.set(radiusKey, PersistentDataType.INTEGER, radius);
        pdc.set(damageKey, PersistentDataType.DOUBLE, baseDamage);
        pdc.set(bonusDamageKey, PersistentDataType.DOUBLE, bonusDamage);
        pdc.set(maxHealthKey, PersistentDataType.DOUBLE, maxHealth);
        pdc.set(arrowsKey, PersistentDataType.INTEGER, arrows);
        pdc.set(followKey, PersistentDataType.BYTE, follow);
        pdc.set(blacklistKey, PersistentDataType.STRING, blacklist);
        golem.setPlayerCreated(false);

        AttributeInstance attr = golem.getAttribute(Attribute.MAX_HEALTH);
        if (attr != null) {
            attr.setBaseValue(maxHealth);
            golem.setHealth(Math.min(maxHealth, attr.getValue()));
        }
    }

    private void linkGolemToBlock(IronGolem golem, Location blockLoc, String ownerName) {
        blockToGolem.put(blockLoc, golem.getUniqueId());
        golemToBlock.put(golem.getUniqueId(), blockLoc);
        spawnBlockLabel(blockLoc, ChatColor.GOLD + "Gólem de " + ChatColor.WHITE + ownerName);
    }

    private void spawnBlockLabel(Location blockLoc, String text) {
        removeBlockLabel(blockLoc);
        Location labelLoc = blockLoc.clone().add(0.5, 1.35, 0.5);
        TextDisplay display = (TextDisplay) blockLoc.getWorld().spawnEntity(labelLoc, EntityType.TEXT_DISPLAY);
        display.setText(text);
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

    // 2. Respawn automático en 30 segundos al morir
    @EventHandler
    public void onGolemDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof IronGolem golem)) return;
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerId = pdc.get(ownerKey, PersistentDataType.STRING);
        if (ownerId == null) return;

        Location blockLoc = golemToBlock.remove(golem.getUniqueId());
        forcedTarget.remove(golem.getUniqueId());
        arrowCooldown.remove(golem.getUniqueId());
        if (blockLoc == null) return;

        blockToGolem.remove(blockLoc);
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");
        RespawnData data = new RespawnData(
                ownerId, ownerName,
                pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24),
                pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 8.0),
                pdc.getOrDefault(bonusDamageKey, PersistentDataType.DOUBLE, 0.0),
                pdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 100.0),
                pdc.getOrDefault(arrowsKey, PersistentDataType.INTEGER, 0),
                pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0),
                pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, ""),
                30
        );
        pendingRespawns.put(blockLoc, data);
        spawnBlockLabel(blockLoc, ChatColor.RED + "Reapareciendo en 30s...");

        Player owner = Bukkit.getPlayer(UUID.fromString(ownerId));
        if (owner != null && owner.isOnline()) {
            owner.sendMessage(ChatColor.YELLOW + "[GolemGuard] Tu gólem ha caído. Reaparecerá en 30 segundos con todas sus mejoras.");
        }
    }

    private void tickRespawns() {
        if (pendingRespawns.isEmpty()) return;
        Iterator> it = pendingRespawns.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Location, RespawnData> entry = it.next();
            Location loc = entry.getKey();
            RespawnData d = entry.getValue();
            int next = d.secondsLeft() - 1;

            if (next <= 0) {
                it.remove();
                if (loc.getBlock().getType() == Material.WAXED_COPPER_BULB) {
                    IronGolem golem = (IronGolem) loc.getWorld().spawnEntity(loc.clone().add(0.5, 1.0, 0.5), EntityType.IRON_GOLEM);
                    initGolemData(golem, d.ownerId(), d.ownerName(), d.radius(), d.baseDamage(), d.bonusDamage(), d.maxHealth(), d.arrows(), d.follow(), d.blacklist());
                    linkGolemToBlock(golem, loc, d.ownerName());
                    Player owner = Bukkit.getPlayer(UUID.fromString(d.ownerId()));
                    if (owner != null && owner.isOnline()) {
                        owner.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Tu gólem ha reaparecido!");
                    }
                } else {
                    removeBlockLabel(loc);
                }
            } else {
                entry.setValue(new RespawnData(d.ownerId(), d.ownerName(), d.radius(), d.baseDamage(), d.bonusDamage(),
                        d.maxHealth(), d.arrows(), d.follow(), d.blacklist(), next));
                UUID labelId = blockToLabel.get(loc);
                if (labelId != null && Bukkit.getEntity(labelId) instanceof TextDisplay td) {
                    td.setText(ChatColor.RED + "Reapareciendo en " + next + "s...");
                }
            }
        }
    }

    // 3. Menú principal y menú de mejoras
    @EventHandler
    public void onBlockInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Block block = event.getClickedBlock();
        if (block.getType() != Material.WAXED_COPPER_BULB) return;

        Location loc = block.getLocation();
        if (pendingRespawns.containsKey(loc)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.YELLOW + "[GolemGuard] Tu gólem reaparecerá en " + pendingRespawns.get(loc).secondsLeft() + "s.");
            return;
        }

        UUID golemId = blockToGolem.get(loc);
        if (golemId == null || !(Bukkit.getEntity(golemId) instanceof IronGolem golem)) return;

        Player player = event.getPlayer();
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");

        if (ownerStr == null || !ownerStr.equals(player.getUniqueId().toString())) {
            player.sendMessage(ChatColor.RED + "[GolemGuard] Este bloque pertenece a " + ChatColor.YELLOW + ownerName + ChatColor.RED + ".");
            return;
        }

        event.setCancelled(true);
        openMainMenu(player, golem, loc);
    }

    private void openMainMenu(Player player, IronGolem golem, Location blockLoc) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());
        int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
        double baseDmg = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 8.0);
        double totalDmg = Math.min(14.0, baseDmg + pdc.getOrDefault(bonusDamageKey, PersistentDataType.DOUBLE, 0.0));
        boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
        String bl = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");

        Inventory inv = Bukkit.createInventory(null, 27, ChatColor.DARK_GRAY + "Gólem de " + ownerName);

        inv.setItem(10, createItem(Material.SPYGLASS, ChatColor.AQUA + "Radio: " + radius + " bloques", ChatColor.GRAY + "Clic para cambiar (12 / 24 / 36)"));
        inv.setItem(11, createItem(Material.IRON_SWORD, ChatColor.RED + "Daño: " + totalDmg + " (" + (totalDmg / 2.0) + "❤)",
                ChatColor.GRAY + "Base: " + baseDmg + " (clic: 6 / 8 / 10)", ChatColor.GRAY + "Tope equilibrado: 14 (7❤)"));
        inv.setItem(13, createItem(Material.ANVIL, ChatColor.LIGHT_PURPLE + "Mejoras e Inventario",
                ChatColor.GRAY + "Subir vida (hierro), daño (espadas)", ChatColor.GRAY + "y cargar flechas."));
        inv.setItem(15, createItem(follow ? Material.LIME_DYE : Material.GRAY_DYE,
                ChatColor.YELLOW + "Modo Seguir: " + (follow ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF"),
                ChatColor.GRAY + "Si está activo, te sigue a todas partes"));
        inv.setItem(16, createItem(Material.PAPER, ChatColor.GOLD + "Blacklist",
                ChatColor.GRAY + (bl.isEmpty() ? "Vacía" : bl), ChatColor.YELLOW + "Clic para añadir/quitar jugador"));
        inv.setItem(22, createItem(Material.WAXED_COPPER_BULB, ChatColor.GREEN + "Guardar Golem en Bloque",
                ChatColor.GRAY + "Dueño: " + ownerName, ChatColor.GRAY + "Recoge el gólem con sus mejoras"));

        openMenuBlock.put(player.getUniqueId(), blockLoc);
        player.openInventory(inv);
    }

    private void openUpgradeMenu(Player player, IronGolem golem, Location blockLoc) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        double maxHp = pdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 100.0);
        double bonusDmg = pdc.getOrDefault(bonusDamageKey, PersistentDataType.DOUBLE, 0.0);
        int arrows = pdc.getOrDefault(arrowsKey, PersistentDataType.INTEGER, 0);

        Inventory inv = Bukkit.createInventory(null, 27, ChatColor.DARK_PURPLE + "Mejoras del Gólem");

        inv.setItem(11, createItem(Material.IRON_INGOT, ChatColor.WHITE + "Vida Máxima: " + (int) maxHp + " / 300",
                ChatColor.GRAY + "Clic para consumir 1 Lingote de Hierro", ChatColor.GREEN + "+10 vida máxima y cura al gólem"));
        inv.setItem(13, createItem(Material.DIAMOND_SWORD, ChatColor.AQUA + "Bono de Daño: +" + bonusDmg + " (Tope total: 14)",
                ChatColor.GRAY + "Clic para consumir 1 espada de tu inventario:",
                ChatColor.WHITE + "Hierro +1 | Diamante +2 | Netherite +3"));
        inv.setItem(15, createItem(Material.ARROW, ChatColor.YELLOW + "Flechas: " + arrows + " / 64",
                ChatColor.GRAY + "Clic para cargar hasta 16 flechas", ChatColor.GRAY + "Dispara si el objetivo está entre 6 y 20 bloques"));
        inv.setItem(22, createItem(Material.BARRIER, ChatColor.RED + "Volver al menú principal"));

        openMenuBlock.put(player.getUniqueId(), blockLoc);
        player.openInventory(inv);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String title = event.getView().getTitle();
        boolean isMain = title.startsWith(ChatColor.DARK_GRAY + "Gólem de ");
        boolean isUpgrade = title.equals(ChatColor.DARK_PURPLE + "Mejoras del Gólem");
        if (!isMain && !isUpgrade) return;
        event.setCancelled(true);

        Location blockLoc = openMenuBlock.get(player.getUniqueId());
        if (blockLoc == null) return;
        UUID golemId = blockToGolem.get(blockLoc);
        if (golemId == null || !(Bukkit.getEntity(golemId) instanceof IronGolem golem)) return;

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        int slot = event.getRawSlot();

        if (isMain) {
            if (slot == 10) {
                int r = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                pdc.set(radiusKey, PersistentDataType.INTEGER, (r == 12) ? 24 : (r == 24 ? 36 : 12));
                openMainMenu(player, golem, blockLoc);
            } else if (slot == 11) {
                double d = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 8.0);
                pdc.set(damageKey, PersistentDataType.DOUBLE, (d == 6.0) ? 8.0 : (d == 8.0 ? 10.0 : 6.0));
                openMainMenu(player, golem, blockLoc);
            } else if (slot == 13) {
                openUpgradeMenu(player, golem, blockLoc);
            } else if (slot == 15) {
                byte f = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0);
                pdc.set(followKey, PersistentDataType.BYTE, (byte) (f == 1 ? 0 : 1));
                openMainMenu(player, golem, blockLoc);
            } else if (slot == 16) {
                player.closeInventory();
                editingBlacklist.put(player.getUniqueId(), blockLoc);
                player.sendMessage(ChatColor.YELLOW + "[GolemGuard] Escribe el nombre del jugador para añadir/quitar de la Blacklist (o 'cancelar'):");
            } else if (slot == 22) {
                player.closeInventory();
                pickupGolemBlock(player, golem, blockLoc);
            }
        } else {
            if (slot == 11) {
                double maxHp = pdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 100.0);
                if (maxHp >= 300.0) {
                    player.sendMessage(ChatColor.YELLOW + "[GolemGuard] Vida máxima alcanzada (300).");
                    return;
                }
                if (consumeOne(player, Material.IRON_INGOT)) {
                    double newHp = Math.min(300.0, maxHp + 10.0);
                    pdc.set(maxHealthKey, PersistentDataType.DOUBLE, newHp);
                    AttributeInstance attr = golem.getAttribute(Attribute.MAX_HEALTH);
                    if (attr != null) attr.setBaseValue(newHp);
                    golem.setHealth(Math.min(newHp, golem.getHealth() + 20.0));
                    player.sendMessage(ChatColor.GREEN + "[GolemGuard] Vida aumentada a " + (int) newHp + ".");
                    openUpgradeMenu(player, golem, blockLoc);
                } else {
                    player.sendMessage(ChatColor.RED + "[GolemGuard] Necesitas 1 Lingote de Hierro en tu inventario.");
                }
            } else if (slot == 13) {
                double base = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 8.0);
                double bonus = pdc.getOrDefault(bonusDamageKey, PersistentDataType.DOUBLE, 0.0);
                if (base + bonus >= 14.0) {
                    player.sendMessage(ChatColor.YELLOW + "[GolemGuard] Daño máximo equilibrado alcanzado (14 / 7❤).");
                    return;
                }
                double add = 0;
                if (consumeOne(player, Material.IRON_SWORD)) add = 1.0;
                else if (consumeOne(player, Material.DIAMOND_SWORD)) add = 2.0;
                else if (consumeOne(player, Material.NETHERITE_SWORD)) add = 3.0;

                if (add > 0) {
                    double newBonus = Math.min(14.0 - base, bonus + add);
                    pdc.set(bonusDamageKey, PersistentDataType.DOUBLE, newBonus);
                    player.sendMessage(ChatColor.GREEN + "[GolemGuard] Daño mejorado. Total actual: " + (base + newBonus) + ".");
                    openUpgradeMenu(player, golem, blockLoc);
                } else {
                    player.sendMessage(ChatColor.RED + "[GolemGuard] Necesitas una espada de hierro, diamante o netherite en tu inventario.");
                }
            } else if (slot == 15) {
                int current = pdc.getOrDefault(arrowsKey, PersistentDataType.INTEGER, 0);
                if (current >= 64) {
                    player.sendMessage(ChatColor.YELLOW + "[GolemGuard] Ya tiene el máximo de flechas (64).");
                    return;
                }
                int loaded = consumeArrows(player, Math.min(16, 64 - current));
                if (loaded > 0) {
                    pdc.set(arrowsKey, PersistentDataType.INTEGER, current + loaded);
                    player.sendMessage(ChatColor.GREEN + "[GolemGuard] Cargadas " + loaded + " flechas.");
                    openUpgradeMenu(player, golem, blockLoc);
                } else {
                    player.sendMessage(ChatColor.RED + "[GolemGuard] No tienes flechas en tu inventario.");
                }
            } else if (slot == 22) {
                openMainMenu(player, golem, blockLoc);
            }
        }
    }

    private boolean consumeOne(Player player, Material mat) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item != null && item.getType() == mat) {
                if (item.getAmount() > 1) item.setAmount(item.getAmount() - 1);
                else player.getInventory().setItem(i, null);
                return true;
            }
        }
        return false;
    }

    private int consumeArrows(Player player, int max) {
        int taken = 0;
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length && taken < max; i++) {
            ItemStack item = contents[i];
            if (item != null && item.getType() == Material.ARROW) {
                int amt = item.getAmount();
                int take = Math.min(amt, max - taken);
                taken += take;
                if (amt - take > 0) item.setAmount(amt - take);
                else player.getInventory().setItem(i, null);
            }
        }
        return taken;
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

    // 4. Guardar y desplegar como bloque portátil
    private void pickupGolemBlock(Player player, IronGolem golem, Location blockLoc) {
        PersistentDataContainer gpdc = golem.getPersistentDataContainer();
        String ownerName = gpdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());

        ItemStack item = createItem(Material.WAXED_COPPER_BULB, ChatColor.GOLD + "GolemGuard Portátil",
                ChatColor.YELLOW + "Dueño: " + ChatColor.WHITE + ownerName,
                ChatColor.GRAY + "Conserva mejoras, flechas y configuración.");
        ItemMeta meta = item.getItemMeta();
        PersistentDataContainer ipdc = meta.getPersistentDataContainer();
        ipdc.set(blockItemKey, PersistentDataType.BYTE, (byte) 1);
        ipdc.set(ownerNameKey, PersistentDataType.STRING, ownerName);
        ipdc.set(radiusKey, PersistentDataType.INTEGER, gpdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24));
        ipdc.set(damageKey, PersistentDataType.DOUBLE, gpdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 8.0));
        ipdc.set(bonusDamageKey, PersistentDataType.DOUBLE, gpdc.getOrDefault(bonusDamageKey, PersistentDataType.DOUBLE, 0.0));
        ipdc.set(maxHealthKey, PersistentDataType.DOUBLE, gpdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 100.0));
        ipdc.set(arrowsKey, PersistentDataType.INTEGER, gpdc.getOrDefault(arrowsKey, PersistentDataType.INTEGER, 0));
        ipdc.set(followKey, PersistentDataType.BYTE, gpdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0));
        ipdc.set(blacklistKey, PersistentDataType.STRING, gpdc.getOrDefault(blacklistKey, PersistentDataType.STRING, ""));
        item.setItemMeta(meta);

        forcedTarget.remove(golem.getUniqueId());
        golemToBlock.remove(golem.getUniqueId());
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

        initGolemData(
                golem,
                player.getUniqueId().toString(),
                player.getName(),
                ipdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24),
                ipdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 8.0),
                ipdc.getOrDefault(bonusDamageKey, PersistentDataType.DOUBLE, 0.0),
                ipdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 100.0),
                ipdc.getOrDefault(arrowsKey, PersistentDataType.INTEGER, 0),
                ipdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0),
                ipdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "")
        );
        linkGolemToBlock(golem, placed.getLocation(), player.getName());
        player.sendMessage(ChatColor.GREEN + "[GolemGuard] ¡Gólem desplegado con todas tus mejoras!");
    }

    @EventHandler
    public void onBreakBlock(BlockBreakEvent event) {
        Location loc = event.getBlock().getLocation();
        if (pendingRespawns.containsKey(loc)) {
            RespawnData d = pendingRespawns.get(loc);
            if (d.ownerId().equals(event.getPlayer().getUniqueId().toString())) {
                pendingRespawns.remove(loc);
                removeBlockLabel(loc);
            } else {
                event.setCancelled(true);
                event.getPlayer().sendMessage(ChatColor.RED + "[GolemGuard] Este bloque pertenece a " + ChatColor.YELLOW + d.ownerName() + ChatColor.RED + ".");
            }
            return;
        }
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

    // 5. Combate equilibrado (daño 6/8/10 + mejoras, tope 14) y soporte PvP bidireccional
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onCombat(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof IronGolem golem && golem.getPersistentDataContainer().has(damageKey, PersistentDataType.DOUBLE)) {
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            double baseDmg = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 8.0);
            double bonusDmg = pdc.getOrDefault(bonusDamageKey, PersistentDataType.DOUBLE, 0.0);
            event.setDamage(Math.min(14.0, baseDmg + bonusDmg));
            return;
        }

        LivingEntity attackerEntity = null;
        if (event.getDamager() instanceof LivingEntity le) {
            attackerEntity = le;
        } else if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof LivingEntity le) {
            attackerEntity = le;
        }

        // Caso 1: El dueño golpeó a alguien
        if (attackerEntity instanceof Player attacker && event.getEntity() instanceof LivingEntity victim) {
            triggerOwnerGolems(attacker, victim);
        }
        // Caso 2: Alguien golpeó al dueño
        if (event.getEntity() instanceof Player victim && attackerEntity != null) {
            triggerOwnerGolems(victim, attackerEntity);
        }
    }

    private void triggerOwnerGolems(Player owner, LivingEntity target) {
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
                    forcedTarget.put(golem.getUniqueId(), target.getUniqueId());
                    golem.setTarget(target);
                }
            }
        }
    }

    // 6. Bucle cada 1 segundo: Modo seguir, mantener objetivo, disparar flechas y Blacklist
    private void tickGolems() {
        for (World world : Bukkit.getWorlds()) {
            for (IronGolem golem : world.getEntitiesByClass(IronGolem.class)) {
                PersistentDataContainer pdc = golem.getPersistentDataContainer();
                String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
                if (ownerStr == null) continue;

                int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
                String blStr = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");
                int arrows = pdc.getOrDefault(arrowsKey, PersistentDataType.INTEGER, 0);

                if (follow) {
                    Player owner = Bukkit.getPlayer(UUID.fromString(ownerStr));
                    if (owner != null && owner.isOnline() && owner.getWorld().equals(golem.getWorld())) {
                        if (golem.getLocation().distanceSquared(owner.getLocation()) > 14 * 14) {
                            golem.teleport(owner.getLocation());
                        }
                    }
                }

                // Mantener objetivo PvP forzado
                LivingEntity activeTarget = null;
                UUID fId = forcedTarget.get(golem.getUniqueId());
                if (fId != null) {
                    Entity fEntity = Bukkit.getEntity(fId);
                    if (fEntity instanceof LivingEntity le && !le.isDead()
                            && le.getWorld().equals(golem.getWorld())
                            && le.getLocation().distanceSquared(golem.getLocation()) <= radius * radius) {
                        if (!(le instanceof Player p) || (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
                            golem.setTarget(le);
                            activeTarget = le;
                        }
                    } else {
                        forcedTarget.remove(golem.getUniqueId());
                    }
                }

                // Blacklist si no hay objetivo activo
                if (activeTarget == null && !blStr.isEmpty()) {
                    Set<String> bl = new HashSet<>();
                    for (String name : blStr.split(",")) {
                        if (!name.trim().isEmpty()) bl.add(name.trim().toLowerCase());
                    }
                    for (Entity e : golem.getNearbyEntities(radius, radius, radius)) {
                        if (e instanceof Player p && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
                            if (bl.contains(p.getName().toLowerCase())) {
                                forcedTarget.put(golem.getUniqueId(), p.getUniqueId());
                                golem.setTarget(p);
                                activeTarget = p;
                                break;
                            }
                        }
                    }
                }

                // Disparo de flechas si el objetivo está entre 6 y 20 bloques
                if (activeTarget != null && arrows > 0) {
                    int cd = arrowCooldown.getOrDefault(golem.getUniqueId(), 0);
                    if (cd > 0) {
                        arrowCooldown.put(golem.getUniqueId(), cd - 1);
                    } else {
                        double distSq = golem.getLocation().distanceSquared(activeTarget.getLocation());
                        if (distSq >= 36 && distSq <= 400) {
                            Location from = golem.getEyeLocation();
                            Vector dir = activeTarget.getEyeLocation().toVector().subtract(from.toVector()).normalize();
                            Arrow arrow = world.spawnArrow(from.add(dir), dir, 1.6f, 2.0f);
                            arrow.setShooter(golem);
                            arrow.setDamage(2.5);
                            pdc.set(arrowsKey, PersistentDataType.INTEGER, arrows - 1);
                            arrowCooldown.put(golem.getUniqueId(), 2);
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
