package com.reactivemobs;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.util.LandRandomPos;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.hoglin.Zoglin;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ThrownPotion;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.item.*;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.*;

/** All the "live" AI tweaks. Nothing here runs in the End. */
@Mod.EventBusSubscriber(modid = ReactiveMobs.MODID)
public final class Behaviors {
    // ---- Tuning (balance knobs) ----
    static final float HERD_PANIC_DAMAGE   = 5.0f;  // 2.5 hearts (cumulative within 5s)
    static final int   HERD_RADIUS         = 16;
    static final int   HERD_FLEE_TICKS     = 160;   // 8s
    static final float HOSTILE_FLEE_HP     = 3.0f;  // 1.5 hearts (or 15% max HP for big mobs)
    static final int   HOSTILE_FLEE_TICKS  = 100;   // 5s
    static final int   HOSTILE_COOLDOWN    = 600;   // 30s before it may flee again
    static final float COW_HIT_DAMAGE      = 2.0f;  // 1 heart
    static final int   COW_ANGER_TICKS     = 200;
    static final int   WITCH_HEAL_COOLDOWN = 100;
    static final int   PACK_RADIUS         = 12;

    static final Set<EntityType<?>> PANIC_TYPES = Set.of(
            EntityType.SHEEP, EntityType.PIG, EntityType.COW, EntityType.MOOSHROOM,
            EntityType.CHICKEN, EntityType.RABBIT, EntityType.HORSE, EntityType.DONKEY,
            EntityType.MULE, EntityType.STRIDER);

    static final Set<EntityType<?>> PACK_TYPES = Set.of(
            EntityType.ZOMBIE, EntityType.HUSK, EntityType.DROWNED, EntityType.SKELETON,
            EntityType.STRAY, EntityType.WITHER_SKELETON, EntityType.BLAZE,
            EntityType.HOGLIN, EntityType.ZOGLIN, EntityType.VINDICATOR);

    private static final class Flee { ResourceKey<Level> dim; long until; double speed; Vec3 from; }
    private static final class Acc { float total; long last; }
    private static final class Angry { UUID player; long until; long lastHit; }

    private static final Map<UUID, Flee> FLEEING = new HashMap<>();
    private static final Map<UUID, Long> HOSTILE_CD = new HashMap<>();
    private static final Map<UUID, Acc> DAMAGE = new HashMap<>();
    private static final Map<UUID, Angry> ANGRY_COWS = new HashMap<>();
    private static final Map<UUID, Long> PROVOKED_PIGLINS = new HashMap<>();
    private static final Map<UUID, Long> WITCH_CD = new HashMap<>();

    private static boolean isEnd(Level w) { return w.dimension() == Level.END; }

    // =====================================================================
    // Damage hook: herd panic, cow retaliation, pack alert, village defence, piglin provocation
    // =====================================================================
    @SubscribeEvent
    public static void onHurt(LivingHurtEvent event) {
        LivingEntity victim = event.getEntity();
        if (!(victim.level() instanceof ServerLevel level) || isEnd(level)) return;
        DamageSource source = event.getSource();
        float amount = event.getAmount();
        long now = level.getGameTime();

        // Village defence (mob attackers)
        if (source.getEntity() instanceof Monster mobAttacker
                && (victim instanceof Villager || victim instanceof IronGolem)) {
            villageAlarm(level, victim, mobAttacker, now);
        }
        if (victim instanceof Villager && source.getEntity() instanceof ServerPlayer hitter && !hitter.isCreative()) {
            for (Villager v : level.getEntitiesOfClass(Villager.class,
                    victim.getBoundingBox().inflate(16), e -> e != victim && e.isAlive())) {
                startFlee(v, now, 160, 1.2, hitter);
            }
        }

        if (!(source.getEntity() instanceof ServerPlayer player)) return;

        if (victim instanceof AbstractPiglin) {
            for (AbstractPiglin p : level.getEntitiesOfClass(AbstractPiglin.class,
                    victim.getBoundingBox().inflate(16), e -> true)) {
                PROVOKED_PIGLINS.put(p.getUUID(), now);
            }
        }

        if (PANIC_TYPES.contains(victim.getType()) && victim instanceof Animal animal) {
            Acc acc = DAMAGE.computeIfAbsent(animal.getUUID(), k -> new Acc());
            if (now - acc.last > 100) acc.total = 0;
            acc.total += amount;
            acc.last = now;
            if (acc.total >= HERD_PANIC_DAMAGE) {
                acc.total = 0;
                panicHerd(level, animal, player, now);
            }
        }

        if (!player.isCreative() && !player.isSpectator()) packAlert(level, victim, player);
    }

    private static void panicHerd(ServerLevel level, Animal victim, ServerPlayer player, long now) {
        List<Animal> herd = level.getEntitiesOfClass(Animal.class,
                victim.getBoundingBox().inflate(HERD_RADIUS),
                a -> a.isAlive() && PANIC_TYPES.contains(a.getType()));
        for (Animal a : herd) {
            if (a == victim && a instanceof Cow cow && cow.getHealth() > cow.getMaxHealth() * 0.3f) {
                Angry st = new Angry();
                st.player = player.getUUID();
                st.until = now + COW_ANGER_TICKS;
                ANGRY_COWS.put(cow.getUUID(), st);
                continue; // the attacked cow stands its ground
            }
            startFlee(a, now, HERD_FLEE_TICKS, 1.4, player);
        }
    }

    private static void packAlert(ServerLevel level, LivingEntity victim, ServerPlayer player) {
        if (!PACK_TYPES.contains(victim.getType())) return;
        for (Mob m : level.getEntitiesOfClass(Mob.class, victim.getBoundingBox().inflate(PACK_RADIUS),
                o -> o != victim && o.getType() == victim.getType() && o.isAlive())) {
            if (FLEEING.containsKey(m.getUUID())) continue;
            if (m instanceof Hoglin || m instanceof Zoglin) {
                m.getBrain().setMemoryWithExpiry(MemoryModuleType.ATTACK_TARGET, player, 300L);
            } else if (m.getTarget() == null) {
                m.setTarget(player);
            }
        }
    }

    // ---- Village defence: golems rally to a hurt villager/golem, villagers spread panic ----
    private static void villageAlarm(ServerLevel level, LivingEntity victim, Monster attacker, long now) {
        for (IronGolem g : level.getEntitiesOfClass(IronGolem.class,
                victim.getBoundingBox().inflate(28), e -> e.isAlive() && e != victim)) {
            if (g.getTarget() == null) g.setTarget(attacker);
        }
        for (Villager v : level.getEntitiesOfClass(Villager.class,
                victim.getBoundingBox().inflate(16), e -> e != victim && e.isAlive())) {
            startFlee(v, now, 160, 1.2, attacker);
        }
    }

    // ---- Creepers about to blow make animals and villagers back off ----
    private static void creeperPanic(ServerLevel level, ServerPlayer player, long now) {
        for (Creeper c : level.getEntitiesOfClass(Creeper.class,
                player.getBoundingBox().inflate(32), e -> e.isAlive() && e.getSwellDir() > 0)) {
            for (PathfinderMob m : level.getEntitiesOfClass(PathfinderMob.class, c.getBoundingBox().inflate(12),
                    e -> e.isAlive() && (e instanceof Villager || PANIC_TYPES.contains(e.getType())))) {
                startFlee(m, now, 80, 1.5, c);
            }
        }
    }

    // =====================================================================
    // Fleeing helpers
    // =====================================================================
    static void startFlee(Mob mob, long now, int ticks, double speed, LivingEntity threat) {
        if (mob instanceof Villager) {
            // Villagers are brain-driven: feed their native panic memories.
            if (threat != null) {
                var b = mob.getBrain();
                b.setMemoryWithExpiry(MemoryModuleType.HURT_BY_ENTITY, threat, (long) ticks);
                b.setMemoryWithExpiry(MemoryModuleType.NEAREST_HOSTILE, threat, (long) ticks);
            }
            return;
        }
        if (mob instanceof Piglin || mob instanceof Hoglin) {
            var brain = mob.getBrain();
            brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
            Player near = mob.level().getNearestPlayer(mob, 32);
            if (near != null) brain.setMemoryWithExpiry(MemoryModuleType.AVOID_TARGET, near, (long) ticks);
            return;
        }
        if (!(mob instanceof PathfinderMob)) return;
        mob.setTarget(null);
        Flee f = new Flee();
        f.dim = mob.level().dimension();
        f.until = now + ticks;
        f.speed = speed;
        f.from = threat != null ? threat.position() : null;
        FLEEING.put(mob.getUUID(), f);
    }

    private static boolean canLoseMorale(Monster h) {
        return h.isAlive() && !h.isPassenger()
                && !(h instanceof WitherBoss) && !(h instanceof Warden)
                && !(h instanceof Guardian) && !(h instanceof EnderMan)
                && !(h instanceof Vex) && !(h instanceof PiglinBrute)
                && !(h instanceof Raider r && r.hasActiveRaid());
    }

    private static float fleeThreshold(Monster h) {
        return Math.max(HOSTILE_FLEE_HP, h.getMaxHealth() * 0.15f);
    }

    // =====================================================================
    // Per-level tick
    // =====================================================================
    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level)) return;
        if (isEnd(level)) return;
        long now = level.getGameTime();
        if (now % 5 != 0) return;

        runFleeing(level, now);
        runAngryCows(level, now);

        if (now % 10 == 0) {
            for (ServerPlayer player : level.players()) {
                if (player.isSpectator()) continue;
                moraleCheck(level, player, now);
                piglinGoldCheck(level, player, now);
                creeperPanic(level, player, now);
            }
        }
        if (now % 20 == 0) {
            for (ServerPlayer player : level.players()) witchSupport(level, player, now);
        }
        if (now % 6000 == 0) { // housekeeping
            long cutoff = now - 6000;
            HOSTILE_CD.values().removeIf(t -> t < cutoff);
            PROVOKED_PIGLINS.values().removeIf(t -> t < cutoff);
            WITCH_CD.values().removeIf(t -> t < cutoff);
            DAMAGE.values().removeIf(a -> a.last < cutoff);
        }
    }

    private static void runFleeing(ServerLevel level, long now) {
        Iterator<Map.Entry<UUID, Flee>> it = FLEEING.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            Flee f = e.getValue();
            if (f.dim != level.dimension()) continue;
            if (now >= f.until || !(level.getEntity(e.getKey()) instanceof PathfinderMob mob) || !mob.isAlive()) {
                it.remove();
                continue;
            }
            mob.setTarget(null);
            if (now % 10 != 0) continue;
            Player near = level.getNearestPlayer(mob, 32);
            Vec3 from = f.from != null ? f.from
                    : near != null ? near.position() : mob.position().add(mob.getLookAngle());
            Vec3 dest = LandRandomPos.getPosAway(mob, 16, 7, from);
            if (dest != null) mob.getNavigation().moveTo(dest.x, dest.y, dest.z, f.speed);
        }
    }

    private static void runAngryCows(ServerLevel level, long now) {
        Iterator<Map.Entry<UUID, Angry>> it = ANGRY_COWS.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            Angry a = e.getValue();
            if (!(level.getEntity(e.getKey()) instanceof Cow cow)) continue; // other dimension / unloaded
            Player p = level.getPlayerByUUID(a.player);
            if (!cow.isAlive() || p == null || !p.isAlive() || p.isCreative() || p.isSpectator() || now >= a.until) {
                it.remove();
                continue;
            }
            if (cow.getHealth() <= cow.getMaxHealth() * 0.3f) { // badly hurt cow runs instead
                it.remove();
                startFlee(cow, now, HERD_FLEE_TICKS, 1.4, p);
                continue;
            }
            cow.getNavigation().moveTo(p, 1.2);
            cow.getLookControl().setLookAt(p, 30f, 30f);
            if (cow.distanceToSqr(p) <= 4.5 && now - a.lastHit >= 20) {
                a.lastHit = now;
                if (p.hurt(level.damageSources().mobAttack(cow), COW_HIT_DAMAGE)) {
                    p.knockback(0.4, cow.getX() - p.getX(), cow.getZ() - p.getZ());
                    p.hurtMarked = true;
                }
            }
        }
    }

    // ---- Hostile morale: low-HP monsters retreat, nearby same-type allies break too ----
    private static void moraleCheck(ServerLevel level, ServerPlayer player, long now) {
        List<Monster> near = level.getEntitiesOfClass(Monster.class,
                player.getBoundingBox().inflate(32), Behaviors::canLoseMorale);
        for (Monster h : near) {
            if (h.getHealth() > fleeThreshold(h)) continue;
            if (now - HOSTILE_CD.getOrDefault(h.getUUID(), -100000L) < HOSTILE_COOLDOWN) continue;
            retreat(h, now);
            for (Monster ally : level.getEntitiesOfClass(Monster.class, h.getBoundingBox().inflate(8),
                    o -> o != h && o.getType() == h.getType() && canLoseMorale(o)
                            && o.getHealth() <= o.getMaxHealth() * 0.6f)) {
                if (now - HOSTILE_CD.getOrDefault(ally.getUUID(), -100000L) >= HOSTILE_COOLDOWN) retreat(ally, now);
            }
        }
    }

    private static void retreat(Monster h, long now) {
        HOSTILE_CD.put(h.getUUID(), now);
        startFlee(h, now, HOSTILE_FLEE_TICKS, 1.3, null);
    }

    // ---- Piglins ignore players carrying/wearing gold (unless provoked) ----
    static boolean isGold(Item i) {
        return i == Items.GOLD_INGOT || i == Items.GOLD_NUGGET || i == Items.GOLD_BLOCK
                || i == Items.RAW_GOLD || i == Items.RAW_GOLD_BLOCK
                || (i instanceof TieredItem t && t.getTier() == Tiers.GOLD)
                || (i instanceof ArmorItem a && a.getMaterial() == ArmorMaterials.GOLD);
    }

    private static boolean carriesGold(Player p) {
        for (InteractionHand h : InteractionHand.values()) if (isGold(p.getItemInHand(h).getItem())) return true;
        for (ItemStack s : p.getArmorSlots()) if (isGold(s.getItem())) return true;
        return false;
    }

    private static void piglinGoldCheck(ServerLevel level, ServerPlayer player, long now) {
        if (!carriesGold(player)) return;
        for (Piglin pig : level.getEntitiesOfClass(Piglin.class, player.getBoundingBox().inflate(24), e -> true)) {
            Long prov = PROVOKED_PIGLINS.get(pig.getUUID());
            if (prov != null && now - prov < 600) continue;
            var brain = pig.getBrain();
            if (brain.hasMemoryValue(MemoryModuleType.ATTACK_TARGET)) brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
            if (brain.hasMemoryValue(MemoryModuleType.ANGRY_AT)) brain.eraseMemory(MemoryModuleType.ANGRY_AT);
        }
    }

    // ---- Witches throw healing/regeneration at wounded hostile mobs ----
    private static void witchSupport(ServerLevel level, ServerPlayer player, long now) {
        for (Witch witch : level.getEntitiesOfClass(Witch.class, player.getBoundingBox().inflate(40), LivingEntity::isAlive)) {
            if (now - WITCH_CD.getOrDefault(witch.getUUID(), -100000L) < WITCH_HEAL_COOLDOWN) continue;
            List<Monster> hurt = level.getEntitiesOfClass(Monster.class, witch.getBoundingBox().inflate(10),
                    h -> h != witch && !(h instanceof Witch) && h.isAlive()
                            && h.getHealth() < h.getMaxHealth() * 0.6f && witch.hasLineOfSight(h));
            if (hurt.isEmpty()) continue;
            hurt.sort(Comparator.comparingDouble(LivingEntity::getHealth));
            LivingEntity target = hurt.get(0);
            WITCH_CD.put(witch.getUUID(), now);

            // Instant Health would hurt undead, so they get Regeneration instead.
            boolean undead = target.getMobType() == MobType.UNDEAD;
            ItemStack stack = PotionUtils.setPotion(new ItemStack(Items.SPLASH_POTION),
                    undead ? Potions.REGENERATION : Potions.HEALING);
            ThrownPotion potion = new ThrownPotion(level, witch);
            potion.setItem(stack);
            Vec3 vel = target.getDeltaMovement();
            double dx = target.getX() + vel.x - witch.getX();
            double dz = target.getZ() + vel.z - witch.getZ();
            double dy = target.getEyeY() - 1.1 - potion.getY();
            double dist = Math.sqrt(dx * dx + dz * dz);
            potion.setXRot(-20.0f);
            potion.shoot(dx, dy + dist * 0.2, dz, 0.75f, 8.0f);
            level.addFreshEntity(potion);
        }
    }
}
