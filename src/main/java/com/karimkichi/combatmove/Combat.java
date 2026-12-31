package com.karimkichi.bladereaction;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.entity.projectile.EntityPotion;
import net.minecraft.init.MobEffects;
import net.minecraft.init.SoundEvents;
import net.minecraft.item.ItemAxe;
import net.minecraft.item.ItemSword;
import net.minecraft.potion.PotionEffect;
import net.minecraft.util.DamageSource;
import net.minecraft.util.EnumParticleTypes;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.WorldServer;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.NetworkRegistry;

/** Вся боевая логика. Решения принимает только сервер. */
public class Combat {
    private static class State {
        float stamina = 100;
        int sent = -1, combo;
        long swing = -100, dodge = -100, parry = -100, lastSpend = -100, lastHit = -100;
        boolean riposte, full;
    }

    private static final Map<UUID, State> STATES = new HashMap<>();
    /** Не даёт урону по площади вызывать самого себя. */
    private static boolean splashing;

    private static State state(EntityPlayer p) {
        return STATES.computeIfAbsent(p.getUniqueID(), id -> new State());
    }

    private static boolean spend(State s, int cost, long now) {
        if (s.stamina < cost) return false;
        s.stamina -= cost;
        s.lastSpend = now;
        return true;
    }

    private static boolean weapon(EntityPlayer p) {
        return p.getHeldItemMainhand().getItem() instanceof ItemSword
                || p.getHeldItemMainhand().getItem() instanceof ItemAxe;
    }

    static void action(EntityPlayerMP p, int type, int arg) {
        if (!p.isEntityAlive() || p.isSpectator()) return;
        State s = state(p);
        long now = p.world.getTotalWorldTime();
        if (type == BladeReaction.SWING) {
            // Отражать может только меч; частые клики не продлевают окно.
            if (p.getHeldItemMainhand().getItem() instanceof ItemSword && now - s.swing >= 10) s.swing = now;
        } else if (type == BladeReaction.DODGE) {
            if (now - s.dodge >= 14 && spend(s, 25, now)) {
                s.dodge = now;
                animate(p, BladeReaction.DODGE, arg);
                sound(p, SoundEvents.ENTITY_BAT_TAKEOFF, 1.4F);
            }
        } else if (type == BladeReaction.PARRY) {
            if (weapon(p) && now - s.parry >= 20 && spend(s, 15, now)) {
                s.parry = now;
                animate(p, BladeReaction.PARRY, 0);
            }
        } else if (type == BladeReaction.SPIN) {
            if (weapon(p) && spend(s, 40, now)) {
                animate(p, BladeReaction.SPIN, 0);
                splash(p, p, 3.5, damage(p) * 1.2F, null);
                particles(p, EnumParticleTypes.SWEEP_ATTACK, 14, 1.8);
                sound(p, SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 0.7F);
            }
        }
    }

    @SubscribeEvent
    public void tick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof EntityPlayerMP)) return;
        EntityPlayerMP p = (EntityPlayerMP) event.player;
        State s = state(p);
        long now = p.world.getTotalWorldTime();
        if (now - s.lastSpend > 20) s.stamina = Math.min(100, s.stamina + 1.5F);
        if ((int) s.stamina != s.sent) {
            s.sent = (int) s.stamina;
            BladeReaction.NET.sendTo(new BladeReaction.Sync(-1, s.sent), p);
        }
        if (now - s.swing <= 6) deflect(p, now - s.swing <= 2);
    }

    private void deflect(EntityPlayerMP p, boolean perfect) {
        for (Entity e : p.world.getEntitiesWithinAABB(Entity.class, p.getEntityBoundingBox().grow(3.5))) {
            boolean arrow = e instanceof EntityArrow;
            if (e.isDead || !(arrow || e instanceof EntityPotion)) continue;
            Vec3d motion = new Vec3d(e.motionX, e.motionY, e.motionZ);
            // Только летящие в сторону игрока.
            Vec3d toPlayer = p.getPositionEyes(1.0F).subtract(e.getPositionVector());
            if (motion.lengthSquared() < 0.05 || motion.dotProduct(toPlayer) <= 0) continue;

            Entity owner = arrow ? ((EntityArrow) e).shootingEntity : ((EntityPotion) e).getThrower();
            if (owner == p) continue;
            Vec3d aim = owner != null && owner.isEntityAlive()
                    ? owner.getPositionEyes(1.0F).subtract(e.getPositionVector())
                    : p.getLookVec();
            double lift = aim.length() * 0.04;
            if (arrow) {
                EntityArrow a = (EntityArrow) e;
                a.shootingEntity = p;
                a.shoot(aim.x, aim.y + lift, aim.z, 2.2F, 0.0F);
                if (perfect) a.setDamage(a.getDamage() * 2);
                a.velocityChanged = true;
            } else {
                EntityPotion back = new EntityPotion(p.world, p, ((EntityPotion) e).getPotion().copy());
                back.setPosition(e.posX, e.posY, e.posZ);
                back.shoot(aim.x, aim.y + lift * 2, aim.z, 1.1F, 0.0F);
                e.setDead();
                p.world.spawnEntity(back);
            }
            animate(p, BladeReaction.REFLECT, 0);
            particles(p, perfect ? EnumParticleTypes.CRIT_MAGIC : EnumParticleTypes.CRIT, perfect ? 30 : 10, 0.6);
            sound(p, perfect ? SoundEvents.BLOCK_ANVIL_LAND : SoundEvents.ITEM_SHIELD_BLOCK, 1.6F);
        }
    }

    @SubscribeEvent
    public void incoming(LivingAttackEvent event) {
        if (!(event.getEntityLiving() instanceof EntityPlayerMP)) return;
        EntityPlayerMP p = (EntityPlayerMP) event.getEntityLiving();
        DamageSource source = event.getSource();
        State s = state(p);
        long now = p.world.getTotalWorldTime();
        Entity attacker = source.getTrueSource();
        // Уклон спасает только от ударов и снарядов, не от лавы или голода.
        if (now - s.dodge <= 7 && source.getImmediateSource() != null) {
            event.setCanceled(true);
            return;
        }
        if (now - s.parry > 8 || !(attacker instanceof EntityLivingBase)
                || source.getImmediateSource() != attacker) return;
        Vec3d toEnemy = attacker.getPositionVector().subtract(p.getPositionVector());
        if (toEnemy.dotProduct(p.getLookVec()) <= 0) return;
        event.setCanceled(true);
        s.riposte = true;
        EntityLivingBase enemy = (EntityLivingBase) attacker;
        enemy.addPotionEffect(new PotionEffect(MobEffects.SLOWNESS, 40, 5));
        enemy.addPotionEffect(new PotionEffect(MobEffects.WEAKNESS, 40, 2));
        enemy.knockBack(p, 0.6F, p.posX - enemy.posX, p.posZ - enemy.posZ);
        particles(p, EnumParticleTypes.CRIT, 20, 0.5);
        sound(p, SoundEvents.ITEM_SHIELD_BLOCK, 1.2F);
    }

    /** Запоминаем, был ли удар полностью заряжен: позже заряд уже сброшен. */
    @SubscribeEvent
    public void swingStrength(AttackEntityEvent event) {
        if (!event.getEntityPlayer().world.isRemote) {
            state(event.getEntityPlayer()).full = event.getEntityPlayer().getCooledAttackStrength(0.5F) > 0.85F;
        }
    }

    @SubscribeEvent
    public void outgoing(LivingHurtEvent event) {
        DamageSource source = event.getSource();
        if (splashing || !(source.getTrueSource() instanceof EntityPlayerMP)
                || source.getImmediateSource() != source.getTrueSource()) return;
        EntityPlayerMP p = (EntityPlayerMP) source.getTrueSource();
        if (!weapon(p)) return;
        State s = state(p);
        EntityLivingBase target = event.getEntityLiving();
        long now = p.world.getTotalWorldTime();
        float amount = event.getAmount();

        if (s.riposte) {
            amount *= 1.5F;
            s.riposte = false;
        }
        // Топор лучше пробивает бронированных.
        if (p.getHeldItemMainhand().getItem() instanceof ItemAxe && target.getTotalArmorValue() > 0) amount *= 1.2F;

        if (s.full) {
            s.combo = now - s.lastHit <= 30 ? s.combo % 3 + 1 : 1;
            s.lastHit = now;
            animate(p, BladeReaction.COMBO1 + s.combo - 1, 0);
            if (s.combo == 3) {
                amount *= 1.35F;
                target.knockBack(p, 0.9F, p.posX - target.posX, p.posZ - target.posZ);
            }
        }
        if (s.full && target.getHealth() <= target.getMaxHealth() * 0.25F) {
            amount *= 2.0F;
            animate(p, BladeReaction.FINISH, 0);
            particles(p, EnumParticleTypes.CRIT_MAGIC, 25, 1.0);
        }
        if (p.fallDistance >= 2.0F) {
            splash(p, target, 3.0, amount * 0.5F, target);
            particles(p, EnumParticleTypes.EXPLOSION_NORMAL, 20, 1.5);
        }
        event.setAmount(amount);
    }

    private static float damage(EntityPlayer p) {
        return (float) p.getEntityAttribute(SharedMonsterAttributes.ATTACK_DAMAGE).getAttributeValue();
    }

    /** Урон по площади: не задевает других игроков, жителей и животных. */
    private static void splash(EntityPlayer p, Entity center, double radius, float amount, Entity skip) {
        splashing = true;
        try {
            for (EntityLivingBase e : p.world.getEntitiesWithinAABB(EntityLivingBase.class,
                    center.getEntityBoundingBox().grow(radius, 1.0, radius))) {
                if (e == p || e == skip || !(e instanceof net.minecraft.entity.monster.IMob)) continue;
                e.attackEntityFrom(DamageSource.causePlayerDamage(p), amount);
                e.knockBack(p, 0.5F, p.posX - e.posX, p.posZ - e.posZ);
            }
        } finally {
            splashing = false;
        }
    }

    @SubscribeEvent
    public void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        STATES.remove(event.player.getUniqueID());
    }

    /** Отправляет анимацию самому игроку и всем рядом. */
    private static void animate(EntityPlayerMP p, int type, int arg) {
        BladeReaction.NET.sendToAllAround(new BladeReaction.Sync(type, p.getEntityId() * 4 + (arg & 3)),
                new NetworkRegistry.TargetPoint(p.dimension, p.posX, p.posY, p.posZ, 64));
    }

    private static void particles(EntityPlayer p, EnumParticleTypes type, int count, double spread) {
        ((WorldServer) p.world).spawnParticle(type, p.posX, p.posY + 1.1, p.posZ, count,
                spread, 0.4, spread, 0.1);
    }

    private static void sound(EntityPlayer p, SoundEvent sound, float pitch) {
        p.world.playSound(null, p.posX, p.posY, p.posZ, sound, SoundCategory.PLAYERS, 0.7F, pitch);
    }
}
