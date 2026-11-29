package com.reactivemobs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;
import java.util.UUID;

/**
 * Scales hostile mobs to the nearest player's armor ("gear score": armor points + toughness
 * + half a point per enchant level, max 4 counted per enchant). Applied once, when a mob first joins.
 *
 * Fairness: only fills EMPTY slots, tiers are capped (iron weapons; diamond armor only at high score),
 * never netherite, bonuses capped, difficulty scales everything (Easy x0.5, Normal x1, Hard x1.25).
 * Nothing happens in the End or near creative players.
 */
@Mod.EventBusSubscriber(modid = ReactiveMobs.MODID)
public final class Gearing {
    private static final String TAG = "rm_scaled";
    private static final UUID HP_ID  = UUID.fromString("5d1f0c1e-7a3b-4c11-9a10-000000000001");
    private static final UUID DMG_ID = UUID.fromString("5d1f0c1e-7a3b-4c11-9a10-000000000002");
    private static final UUID SPD_ID = UUID.fromString("5d1f0c1e-7a3b-4c11-9a10-000000000003");

    // tier index: 0 leather, 1 chain, 2 iron, 3 diamond
    private static final Item[][] ARMOR = {
            { Items.LEATHER_HELMET, Items.CHAINMAIL_HELMET, Items.IRON_HELMET, Items.DIAMOND_HELMET },
            { Items.LEATHER_CHESTPLATE, Items.CHAINMAIL_CHESTPLATE, Items.IRON_CHESTPLATE, Items.DIAMOND_CHESTPLATE },
            { Items.LEATHER_LEGGINGS, Items.CHAINMAIL_LEGGINGS, Items.IRON_LEGGINGS, Items.DIAMOND_LEGGINGS },
            { Items.LEATHER_BOOTS, Items.CHAINMAIL_BOOTS, Items.IRON_BOOTS, Items.DIAMOND_BOOTS } };
    private static final EquipmentSlot[] SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET };
    private static final Item[] SWORDS = { Items.WOODEN_SWORD, Items.STONE_SWORD, Items.IRON_SWORD, Items.DIAMOND_SWORD };
    private static final Item[] AXES   = { Items.WOODEN_AXE, Items.STONE_AXE, Items.IRON_AXE, Items.DIAMOND_AXE };

    public static float gearScore(Player p) {
        float s = 0;
        for (ItemStack st : p.getArmorSlots()) {
            if (st.getItem() instanceof ArmorItem a) s += a.getDefense() + a.getToughness();
            for (Map.Entry<Enchantment, Integer> e : EnchantmentHelper.getEnchantments(st).entrySet()) {
                s += Math.min(e.getValue(), 4) * 0.5f;
            }
        }
        return Math.min(s, 45f);
    }

    private static boolean getsStats(Mob m) {
        return m instanceof Zombie || m instanceof AbstractSkeleton
                || m instanceof Creeper || m instanceof Spider;
    }

    private static boolean getsGear(Mob m) {
        return (m instanceof Zombie && !(m instanceof ZombifiedPiglin))
                || (m instanceof AbstractSkeleton && !(m instanceof WitherSkeleton));
    }

    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.dimension() == Level.END) return;
        if (!(event.getEntity() instanceof Mob mob) || !getsStats(mob)) return;
        if (mob.getTags().contains(TAG)) return;
        if (level.getDifficulty() == Difficulty.PEACEFUL) return;
        Player p = level.getNearestPlayer(mob, 96);
        if (p == null || p.isCreative() || p.isSpectator()) return;
        mob.addTag(TAG);

        float score = gearScore(p);
        float diff = switch (level.getDifficulty()) { case EASY -> 0.5f; case HARD -> 1.25f; default -> 1.0f; };

        applyStats(mob, score, diff);
        if (getsGear(mob) && !mob.isBaby()) applyGear(mob, score, diff, level.random);
    }

    private static void add(Mob m, Attribute attr, UUID id, String name, double v, AttributeModifier.Operation op) {
        AttributeInstance inst = m.getAttribute(attr);
        if (inst == null || v == 0 || inst.getModifier(id) != null) return;
        inst.addPermanentModifier(new AttributeModifier(id, name, v, op));
    }

    private static void applyStats(Mob mob, float score, float diff) {
        double hp = Math.min(6.0, 2.0 + score / 6.0) * diff;                  // +1..+3 hearts
        add(mob, Attributes.MAX_HEALTH, HP_ID, "rm_hp", hp, AttributeModifier.Operation.ADDITION);
        if (mob instanceof Zombie) {
            double dmg = (score >= 24 ? 2 : score >= 14 ? 1 : 0) * diff;     // up to +1 heart
            add(mob, Attributes.ATTACK_DAMAGE, DMG_ID, "rm_dmg", dmg, AttributeModifier.Operation.ADDITION);
        }
        if (mob instanceof Zombie || mob instanceof Creeper) {
            add(mob, Attributes.MOVEMENT_SPEED, SPD_ID, "rm_spd", 0.05, AttributeModifier.Operation.MULTIPLY_BASE);
        }
        mob.setHealth(mob.getMaxHealth());
    }

    private static int armorTier(float score) {
        if (score < 6) return -1;
        if (score < 10) return 0;
        if (score < 14) return 1;
        if (score < 20) return 2;
        return 3; // diamond only for well-geared players; never netherite
    }

    private static ItemStack maybeEnchant(ItemStack stack, float score, float diff, RandomSource rnd) {
        if (score < 10) return stack;
        float chance = Math.min(0.6f, (score - 8f) * 0.03f) * diff;
        if (rnd.nextFloat() >= chance) return stack;
        int level = Math.min(30, (int) (score * 0.7f * diff));
        return EnchantmentHelper.enchantItem(rnd, stack, Math.max(level, 5), false);
    }

    private static void applyGear(Mob mob, float score, float diff, RandomSource rnd) {
        int tier = armorTier(score);
        if (tier >= 0) {
            float slotChance = Math.min(0.5f, 0.10f + score * 0.012f) * diff;
            for (int i = 0; i < 4; i++) {
                if (!mob.getItemBySlot(SLOTS[i]).isEmpty() || rnd.nextFloat() >= slotChance) continue;
                int t = (tier > 0 && rnd.nextFloat() < 0.25f) ? tier - 1 : tier;
                mob.setItemSlot(SLOTS[i], maybeEnchant(new ItemStack(ARMOR[i][t]), score, diff, rnd));
            }
        }
        if (mob instanceof AbstractSkeleton) {
            ItemStack bow = mob.getMainHandItem();
            if (bow.is(Items.BOW)) mob.setItemSlot(EquipmentSlot.MAINHAND, maybeEnchant(bow, score, diff, rnd));
        } else if (mob.getMainHandItem().isEmpty() && tier >= 0) {
            float wChance = Math.min(0.6f, 0.20f + score * 0.015f) * diff;
            if (rnd.nextFloat() < wChance) {
                int wt = Math.min(tier, 2);                        // iron cap...
                if (score >= 30 && rnd.nextFloat() < 0.15f) wt = 3; // ...except rarely for top-geared players
                Item w = rnd.nextBoolean() ? SWORDS[wt] : AXES[wt];
                mob.setItemSlot(EquipmentSlot.MAINHAND, maybeEnchant(new ItemStack(w), score, diff, rnd));
            }
        }
    }
}
