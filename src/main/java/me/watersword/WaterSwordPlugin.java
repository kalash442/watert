package me.watersword;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class WaterSwordPlugin extends JavaPlugin implements Listener {
    private static final NamespacedKey MODEL = new NamespacedKey("watersword", "water_sword");

    private static final class TrapState {
        final Location anchor;
        final boolean gravity;
        final boolean ai;
        TrapState(Location anchor, boolean gravity, boolean ai) {
            this.anchor = anchor;
            this.gravity = gravity;
            this.ai = ai;
        }
    }

    private final Map<UUID, TrapState> trapped = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        for (Map.Entry<UUID, TrapState> entry : trapped.entrySet()) {
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (entity != null && entity.isValid()) release(entity, entry.getValue());
        }
        trapped.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);
        ItemMeta meta = sword.getItemMeta();
        meta.setItemModel(MODEL);
        meta.displayName(Component.text("Water Sword"));
        sword.setItemMeta(meta);
        player.getInventory().addItem(sword);
        return true;
    }

    private boolean isWaterSword(ItemStack item) {
        if (item == null || !item.getType().name().endsWith("_SWORD") || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta.hasItemModel() && MODEL.equals(meta.getItemModel())) return true;
        if (!meta.hasDisplayName()) return false;
        String name = PlainTextComponentSerializer.plainText().serialize(meta.displayName());
        return name.equals("Water Sword") || name.equals("Водяной меч");
    }

    @EventHandler
    public void onUse(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (action == Action.RIGHT_CLICK_BLOCK && !player.isSneaking()
                && event.getClickedBlock().getType().isInteractable()) return;
        ItemStack item = event.getItem();
        if (!isWaterSword(item) || !player.hasPermission("watersword.use")) return;

        if (player.isSneaking()) {
            event.setCancelled(true);
            if (player.hasCooldown(item)) return;
            player.setCooldown(item, getConfig().getInt("bubble-cooldown-seconds", 45) * 20);
            trapTarget(player);
        } else {
            if (player.hasCooldown(item)) return;
            player.setCooldown(item, getConfig().getInt("cooldown-seconds") * 20);
            launchWave(player);
        }
    }

    private void trapTarget(Player caster) {
        double range = getConfig().getDouble("bubble-range", 20.0);
        Entity target = caster.getWorld().rayTraceEntities(
                caster.getEyeLocation(),
                caster.getEyeLocation().getDirection(),
                range,
                0.8,
                entity -> entity instanceof LivingEntity
                        && !(entity instanceof ArmorStand)
                        && !entity.equals(caster)
                        && !trapped.containsKey(entity.getUniqueId())
        ) == null ? null : caster.getWorld().rayTraceEntities(
                caster.getEyeLocation(),
                caster.getEyeLocation().getDirection(),
                range,
                0.8,
                entity -> entity instanceof LivingEntity
                        && !(entity instanceof ArmorStand)
                        && !entity.equals(caster)
                        && !trapped.containsKey(entity.getUniqueId())
        ).getHitEntity();

        if (!(target instanceof LivingEntity living)) {
            caster.sendMessage(ChatColor.AQUA + "Ты не попал в противника!");
            return;
        }
        if (living instanceof Player victim && !caster.canSee(victim)) return;

        Location anchor = living.getLocation().clone().add(0, getConfig().getDouble("bubble-lift", 6.0), 0);
        boolean oldGravity = living.hasGravity();
        boolean oldAI = !(living instanceof Mob mob) || mob.hasAI();
        trapped.put(living.getUniqueId(), new TrapState(anchor, oldGravity, oldAI));

        living.setGravity(false);
        if (living instanceof Mob mob) mob.setAI(false);
        living.setFallDistance(0);
        living.teleport(anchor);
        living.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 20 * 8, 255, false, false, false));
        living.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, 20 * 8, 128, false, false, false));
        living.getWorld().playSound(anchor, Sound.BLOCK_BUBBLE_COLUMN_WHIRLPOOL_AMBIENT, 1.2f, 0.7f);
        caster.sendMessage(ChatColor.AQUA + "Водяная тюрьма захватила цель!");

        new BukkitRunnable() {
            int ticks = 0;
            final int duration = getConfig().getInt("bubble-duration-seconds", 6) * 20;

            @Override
            public void run() {
                if (!living.isValid() || living.isDead() || ticks >= duration) {
                    TrapState state = trapped.remove(living.getUniqueId());
                    if (state != null && living.isValid()) release(living, state);
                    cancel();
                    return;
                }
                living.teleport(anchor);
                living.setVelocity(new Vector(0, 0, 0));
                living.setFallDistance(0);
                spawnBubble(living.getWorld(), anchor);
                if (ticks % 20 == 0) {
                    living.getWorld().playSound(anchor, Sound.BLOCK_BUBBLE_COLUMN_UPWARDS_INSIDE, 0.35f, 1.2f);
                }
                ticks++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void spawnBubble(World world, Location center) {
        double radius = 1.35;
        for (int yStep = 0; yStep <= 10; yStep++) {
            double y = yStep * 0.25;
            for (int i = 0; i < 12; i++) {
                double angle = (Math.PI * 2 * i / 12.0) + (yStep * 0.18);
                Location point = center.clone().add(Math.cos(angle) * radius, y, Math.sin(angle) * radius);
                world.spawnParticle(Particle.BUBBLE, point, 1, 0.02, 0.02, 0.02, 0);
                if (i % 3 == 0) {
                    world.spawnParticle(Particle.DUST, point, 1, 0, 0, 0,
                            new Particle.DustOptions(Color.fromRGB(45, 170, 255), 1.3f));
                }
            }
        }
        world.spawnParticle(Particle.BUBBLE_COLUMN_UP, center.clone().add(0, 1.2, 0),
                8, 0.45, 0.8, 0.45, 0.02);
    }

    private void release(Entity entity, TrapState state) {
        entity.setGravity(state.gravity);
        if (entity instanceof Mob mob) mob.setAI(state.ai);
        entity.removePotionEffect(PotionEffectType.SLOWNESS);
        entity.removePotionEffect(PotionEffectType.JUMP_BOOST);
        entity.setFallDistance(0);
        entity.setVelocity(new Vector(0, 0.15, 0));
        entity.getWorld().playSound(entity.getLocation(), Sound.BLOCK_GLASS_BREAK, 0.7f, 1.5f);
        entity.getWorld().spawnParticle(Particle.SPLASH, entity.getLocation().add(0, 1, 0),
                30, 0.7, 0.8, 0.7, 0.08);
    }

    @EventHandler
    public void onTrappedInteract(PlayerInteractEvent event) {
        if (trapped.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void onTrappedAttack(EntityDamageByEntityEvent event) {
        if (trapped.containsKey(event.getDamager().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void onTrappedDrop(PlayerDropItemEvent event) {
        if (trapped.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void onTrappedSwap(PlayerSwapHandItemsEvent event) {
        if (trapped.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void onTrappedMove(PlayerMoveEvent event) {
        if (!trapped.containsKey(event.getPlayer().getUniqueId())) return;
        if (event.getTo() != null && (event.getFrom().getX() != event.getTo().getX()
                || event.getFrom().getY() != event.getTo().getY()
                || event.getFrom().getZ() != event.getTo().getZ())) {
            Location from = event.getFrom();
            Location to = event.getTo();
            if (to != null) {
                to.setX(from.getX());
                to.setY(from.getY());
                to.setZ(from.getZ());
                event.setTo(to);
            }
        }
    }

    @EventHandler
    public void onTrappedBreak(org.bukkit.event.block.BlockBreakEvent event) {
        if (trapped.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void onTrappedPlace(org.bukkit.event.block.BlockPlaceEvent event) {
        if (trapped.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    private void launchWave(Player player) {
        World world = player.getWorld();
        Location start = player.getLocation();
        double yaw = Math.toRadians(start.getYaw());
        Vector forward = new Vector(-Math.sin(yaw), 0, Math.cos(yaw));
        Vector side = new Vector(-forward.getZ(), 0, forward.getX());
        int distance = getConfig().getInt("distance");
        double half = getConfig().getDouble("width") / 2.0;
        Set<UUID> hit = new HashSet<>();
        Particle.DustOptions blue = new Particle.DustOptions(Color.fromRGB(40, 140, 255), 1.6f);
        world.playSound(start, Sound.ITEM_TRIDENT_RIPTIDE_1, 1f, 1f);

        new BukkitRunnable() {
            int step = 1;
            @Override
            public void run() {
                if (step > distance || !player.isOnline() || player.getWorld() != world) {
                    cancel();
                    return;
                }
                Location center = start.clone().add(forward.clone().multiply(step));
                for (double s = -half; s <= half; s += 0.5) {
                    Location p = center.clone().add(side.clone().multiply(s));
                    double crest = 0.6 + 0.4 * Math.cos(s / half * Math.PI / 2);
                    world.spawnParticle(Particle.DUST, p.clone().add(0, crest, 0), 2, 0.15, 0.25, 0.15, 0, blue);
                    world.spawnParticle(Particle.SPLASH, p.clone().add(0, 0.3, 0), 6, 0.2, 0.2, 0.2, 0);
                    world.spawnParticle(Particle.BUBBLE_POP, p.clone().add(0, crest + 0.3, 0), 1, 0.1, 0.1, 0.1, 0);
                }
                world.playSound(center, Sound.ENTITY_PLAYER_SPLASH, 0.5f, 1.2f);

                for (Entity entity : world.getNearbyEntities(center, half + 1, 3, half + 1)) {
                    if (!(entity instanceof LivingEntity target) || entity instanceof ArmorStand) continue;
                    if (entity.equals(player) || hit.contains(entity.getUniqueId())) continue;
                    Vector rel = entity.getLocation().toVector().subtract(start.toVector());
                    double ahead = rel.dot(forward);
                    if (ahead < step - 1 || ahead > step + 0.5) continue;
                    if (Math.abs(rel.dot(side)) > half || rel.getY() < -1.5 || rel.getY() > 2.5) continue;
                    hit.add(entity.getUniqueId());
                    double before = target.getHealth() + target.getAbsorptionAmount();
                    target.damage(getConfig().getDouble("damage"), player);
                    if (target.getHealth() + target.getAbsorptionAmount() >= before) continue;
                    target.setVelocity(forward.clone().multiply(getConfig().getDouble("knockback")).setY(0.5));
                    target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS,
                            getConfig().getInt("slow-seconds") * 20,
                            Math.max(0, getConfig().getInt("slow-level") - 1)));
                }
                step++;
            }
        }.runTaskTimer(this, 0L, 2L);
    }
}
