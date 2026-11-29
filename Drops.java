package com.reactivemobs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Small, "makes sense" extra drops. Player kills only, Overworld + Nether only.
 * Nothing rare; Looting adds +5% per level.
 */
@Mod.EventBusSubscriber(modid = ReactiveMobs.MODID)
public final class Drops {
    private record Rule(Item item, float chance, int min, int max) {}

    private static final Map<EntityType<?>, List<Rule>> RULES = new HashMap<>();

    private static void add(EntityType<?> t, Item i, float chance, int min, int max) {
        RULES.computeIfAbsent(t, k -> new ArrayList<>()).add(new Rule(i, chance, min, max));
    }

    static {
        add(EntityType.COW, Items.BONE, 0.25f, 1, 1);
        add(EntityType.MOOSHROOM, Items.BONE, 0.25f, 1, 1);
        add(EntityType.PIG, Items.BONE, 0.20f, 1, 1);
        add(EntityType.SHEEP, Items.BONE, 0.20f, 1, 1);
        add(EntityType.CHICKEN, Items.BONE, 0.15f, 1, 1);
        add(EntityType.CHICKEN, Items.FEATHER, 0.30f, 1, 1);
        add(EntityType.HORSE, Items.LEATHER, 0.50f, 1, 2);
        add(EntityType.DONKEY, Items.LEATHER, 0.50f, 1, 2);
        add(EntityType.MULE, Items.LEATHER, 0.50f, 1, 2);
        add(EntityType.ZOMBIE, Items.BONE, 0.12f, 1, 1);
        add(EntityType.HUSK, Items.BONE, 0.12f, 1, 1);
        add(EntityType.DROWNED, Items.BONE, 0.12f, 1, 1);
        add(EntityType.SKELETON, Items.BONE, 0.30f, 1, 2);
        add(EntityType.SKELETON, Items.STRING, 0.10f, 1, 1);
        add(EntityType.STRAY, Items.BONE, 0.30f, 1, 2);
        add(EntityType.SPIDER, Items.STRING, 0.25f, 1, 1);
        add(EntityType.CAVE_SPIDER, Items.STRING, 0.25f, 1, 1);
        add(EntityType.CREEPER, Items.GUNPOWDER, 0.20f, 1, 1);
        add(EntityType.PIGLIN, Items.GOLD_NUGGET, 0.50f, 1, 3);
        add(EntityType.ZOMBIFIED_PIGLIN, Items.GOLD_NUGGET, 0.50f, 1, 2);
        add(EntityType.HOGLIN, Items.LEATHER, 0.40f, 1, 2);
        add(EntityType.WITHER_SKELETON, Items.BONE, 0.30f, 1, 2);
        add(EntityType.BLAZE, Items.BLAZE_POWDER, 0.30f, 1, 1);
        add(EntityType.STRIDER, Items.STRING, 0.25f, 1, 2);
    }

    @SubscribeEvent
    public static void onDrops(LivingDropsEvent event) {
        LivingEntity entity = event.getEntity();
        if (!(entity.level() instanceof ServerLevel level) || level.dimension() == Level.END) return;
        if (!(event.getSource().getEntity() instanceof Player) || entity.isBaby()) return;
        List<Rule> rules = RULES.get(entity.getType());
        if (rules == null) return;
        int looting = event.getLootingLevel();
        for (Rule r : rules) {
            if (level.random.nextFloat() < r.chance() + 0.05f * looting) {
                int n = r.min() + level.random.nextInt(r.max() - r.min() + 1);
                event.getDrops().add(new ItemEntity(level, entity.getX(), entity.getY(), entity.getZ(),
                        new ItemStack(r.item(), n)));
            }
        }
    }
}
