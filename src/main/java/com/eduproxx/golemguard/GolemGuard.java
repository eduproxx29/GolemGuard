package com.eduproxx.golemguard;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.UUID;

public class GolemGuard extends JavaPlugin implements Listener {

    private NamespacedKey ownerKey;

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "golem_owner");
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("GolemGuard activado correctamente.");
    }

    // Guarda al jugador más cercano como dueño cuando se construye un Iron Golem
    @EventHandler
    public void onGolemSpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof IronGolem golem)) return;

        Player nearest = golem.getWorld().getPlayers().stream()
                .filter(p -> p.getLocation().distanceSquared(golem.getLocation()) <= 64)
                .min((a, b) -> Double.compare(
                        a.getLocation().distanceSquared(golem.getLocation()),
                        b.getLocation().distanceSquared(golem.getLocation())))
                .orElse(null);

        if (nearest != null) {
            golem.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, nearest.getUniqueId().toString());
            golem.setPlayerCreated(true);
        }
    }

    // Si alguien golpea al dueño o el dueño golpea a alguien, los golems cercanos atacan
    @EventHandler
    public void onCombat(EntityDamageByEntityEvent event) {
        LivingEntity target = null;
        Player owner = null;

        // Caso 1: Un jugador o mob golpea al dueño
        if (event.getEntity() instanceof Player victim && event.getDamager() instanceof LivingEntity attacker) {
            owner = victim;
            target = attacker;
        }
        // Caso 2: El dueño golpea a un jugador o mob
        else if (event.getDamager() instanceof Player attacker && event.getEntity() instanceof LivingEntity victim) {
            owner = attacker;
            target = victim;
        }

        if (owner == null || target == null || target.equals(owner)) return;
        UUID ownerId = owner.getUniqueId();

        // Ordena a los Iron Golems del dueño en un radio de 24 bloques atacar al objetivo
        for (IronGolem golem : owner.getWorld().getEntitiesByClass(IronGolem.class)) {
            String savedOwner = golem.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
            if (savedOwner != null && savedOwner.equals(ownerId.toString())) {
                if (golem.getLocation().distanceSquared(owner.getLocation()) <= 24 * 24) {
                    golem.setTarget(target);
                }
            }
        }
    }
}
