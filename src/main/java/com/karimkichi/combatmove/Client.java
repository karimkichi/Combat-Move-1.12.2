package com.karimkichi.bladereaction;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.MathHelper;
import net.minecraftforge.client.event.EntityViewRenderEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.client.event.RenderSpecificHandEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.input.Keyboard;

public class Client {
    private static final String CATEGORY = "Клинок и реакция";
    private static final KeyBinding DODGE = new KeyBinding("Уклон", Keyboard.KEY_LMENU, CATEGORY);
    private static final KeyBinding PARRY = new KeyBinding("Парирование", Keyboard.KEY_R, CATEGORY);
    private static final KeyBinding SPIN = new KeyBinding("Круговой удар (удерживать)", Keyboard.KEY_V, CATEGORY);

    private static class Anim {
        int type, side;
        long start;
    }

    private static final Map<Integer, Anim> ANIMS = new HashMap<>();
    private static int stamina = 100, charge, dodgeCooldown;
    private static boolean attackWasDown, dodgeWasDown, parryWasDown;

    static void init() {
        ClientRegistry.registerKeyBinding(DODGE);
        ClientRegistry.registerKeyBinding(PARRY);
        ClientRegistry.registerKeyBinding(SPIN);
        MinecraftForge.EVENT_BUS.register(new Client());
    }

    static void receive(int type, int value) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.addScheduledTask(() -> {
            if (type < 0) {
                stamina = value;
            } else if (mc.world != null) {
                Anim a = new Anim();
                a.type = type;
                a.side = value & 3;
                a.start = mc.world.getTotalWorldTime();
                ANIMS.put(value >> 2, a);
            }
        });
    }

    private static void send(int type, int arg) {
        BladeReaction.NET.sendToServer(new BladeReaction.Action(type, arg));
    }

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP p = mc.player;
        if (event.phase != TickEvent.Phase.END || p == null || mc.isGamePaused()) return;
        if (dodgeCooldown > 0) dodgeCooldown--;
        boolean free = mc.currentScreen == null;
        boolean attack = free && mc.gameSettings.keyBindAttack.isKeyDown();
        boolean dodge = free && DODGE.isKeyDown();
        boolean parry = free && PARRY.isKeyDown();
        if (attack && !attackWasDown) send(BladeReaction.SWING, 0);
        if (parry && !parryWasDown) send(BladeReaction.PARRY, 0);
        if (dodge && !dodgeWasDown && dodgeCooldown == 0 && stamina >= 25 && p.onGround) dodge(p);
        attackWasDown = attack;
        dodgeWasDown = dodge;
        parryWasDown = parry;

        if (free && SPIN.isKeyDown()) {
            charge = Math.min(20, charge + 1);
        } else {
            if (charge >= 20 && stamina >= 40) send(BladeReaction.SPIN, 0);
            charge = 0;
        }
    }

    /** Движением управляет клиент, поэтому рывок не дёргается из-за пинга. */
    private void dodge(EntityPlayerSP p) {
        float forward = Math.signum(p.movementInput.moveForward);
        float strafe = Math.signum(p.movementInput.moveStrafe);
        if (forward == 0 && strafe == 0) forward = -1;
        float yaw = p.rotationYaw * 0.017453292F;
        double x = strafe * MathHelper.cos(yaw) - forward * MathHelper.sin(yaw);
        double z = forward * MathHelper.cos(yaw) + strafe * MathHelper.sin(yaw);
        double length = Math.sqrt(x * x + z * z);
        p.motionX = x / length * 0.9;
        p.motionZ = z / length * 0.9;
        p.motionY = 0.18;
        dodgeCooldown = 14;
        send(BladeReaction.DODGE, strafe > 0 ? 1 : strafe < 0 ? 2 : forward < 0 ? 3 : 0);
    }

    private static int length(int type) {
        return type == BladeReaction.SPIN || type == BladeReaction.FINISH ? 12 : 8;
    }

    /** Прогресс анимации 0..1 или -1, если она не идёт. */
    private static float progress(Anim a, float partial) {
        if (a == null || Minecraft.getMinecraft().world == null) return -1;
        float t = (Minecraft.getMinecraft().world.getTotalWorldTime() - a.start + partial) / length(a.type);
        return t < 0 || t >= 1 ? -1 : t;
    }

    /** Плавная волна: 0 в начале и конце, 1 в середине. */
    private static float wave(float t) {
        float s = MathHelper.sin(t * (float) Math.PI);
        return s * s;
    }

    private static float smooth(float t) {
        return t * t * (3 - 2 * t);
    }

    @SubscribeEvent
    public void hand(RenderSpecificHandEvent event) {
        if (event.getHand() != EnumHand.MAIN_HAND) return;
        EntityPlayerSP p = Minecraft.getMinecraft().player;
        float partial = event.getPartialTicks();
        if (charge > 0) {
            float c = smooth(Math.min(1, (charge - 1 + partial) / 20));
            GlStateManager.translate(0.12F * c, 0.05F * c, 0.1F * c);
            GlStateManager.rotate(-12 * c, 0, 0, 1);
        }
        Anim a = ANIMS.get(p.getEntityId());
        float t = progress(a, partial);
        if (t < 0) return;
        float w = wave(t);
        switch (a.type) {
            case BladeReaction.PARRY:
                GlStateManager.translate(-0.35F * w, 0.12F * w, 0);
                GlStateManager.rotate(35 * w, 0, 0, 1);
                break;
            case BladeReaction.REFLECT:
                GlStateManager.translate(-0.25F * w, 0.08F * w, -0.15F * w);
                GlStateManager.rotate(25 * w, 0, 1, 0);
                break;
            case BladeReaction.COMBO1:
                GlStateManager.rotate(14 * w, 0, 0, 1);
                break;
            case BladeReaction.COMBO2:
                GlStateManager.rotate(-14 * w, 0, 0, 1);
                break;
            case BladeReaction.COMBO3:
            case BladeReaction.FINISH:
                GlStateManager.translate(0, 0.15F * w, -0.25F * w);
                GlStateManager.rotate(-18 * w, 1, 0, 0);
                break;
            case BladeReaction.SPIN:
                GlStateManager.translate(-0.5F * w, 0, -0.2F * w);
                GlStateManager.rotate(30 * w, 0, 1, 0);
                break;
            default:
                GlStateManager.translate(0, -0.15F * w, 0);
        }
    }

    /** Лёгкий наклон камеры при боковом уклоне. */
    @SubscribeEvent
    public void camera(EntityViewRenderEvent.CameraSetup event) {
        EntityPlayerSP p = Minecraft.getMinecraft().player;
        if (p == null) return;
        Anim a = ANIMS.get(p.getEntityId());
        float t = progress(a, (float) event.getRenderPartialTicks());
        if (t < 0 || a.type != BladeReaction.DODGE || (a.side != 1 && a.side != 2)) return;
        event.setRoll(event.getRoll() + (a.side == 1 ? -5 : 5) * wave(t));
    }

    /** Движения всего тела, видны от третьего лица и другим игрокам. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void body(RenderPlayerEvent.Pre event) {
        GlStateManager.pushMatrix();
        Anim a = ANIMS.get(event.getEntityPlayer().getEntityId());
        float t = progress(a, event.getPartialRenderTick());
        if (t < 0) return;
        float w = wave(t);
        float yaw = event.getEntityPlayer().renderYawOffset;
        GlStateManager.translate(event.getX(), event.getY() + 0.9, event.getZ());
        GlStateManager.rotate(-yaw, 0, 1, 0);
        if (a.type == BladeReaction.SPIN) {
            GlStateManager.rotate(360 * smooth(t), 0, 1, 0);
        } else if (a.type == BladeReaction.DODGE) {
            if (a.side == 1 || a.side == 2) GlStateManager.rotate((a.side == 1 ? -30 : 30) * w, 0, 0, 1);
            else GlStateManager.rotate((a.side == 3 ? -25 : 30) * w, 1, 0, 0);
        } else if (a.type == BladeReaction.PARRY) {
            GlStateManager.rotate(-10 * w, 1, 0, 0);
        } else if (a.type == BladeReaction.COMBO3 || a.type == BladeReaction.FINISH) {
            GlStateManager.rotate(18 * w, 1, 0, 0);
        } else {
            GlStateManager.rotate((a.type == BladeReaction.COMBO2 ? -20 : 20) * w, 0, 1, 0);
        }
        GlStateManager.rotate(yaw, 0, 1, 0);
        GlStateManager.translate(-event.getX(), -event.getY() - 0.9, -event.getZ());
    }

    @SubscribeEvent
    public void bodyEnd(RenderPlayerEvent.Post event) {
        GlStateManager.popMatrix();
    }

    @SubscribeEvent
    public void hud(RenderGameOverlayEvent.Post event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (event.getType() != RenderGameOverlayEvent.ElementType.FOOD || mc.player == null) return;
        int x = event.getResolution().getScaledWidth() / 2 + 10;
        int y = event.getResolution().getScaledHeight() - 43;
        Gui.drawRect(x, y, x + 81, y + 3, 0xFF202020);
        Gui.drawRect(x, y, x + 81 * stamina / 100, y + 3, stamina >= 25 ? 0xFFE8C547 : 0xFFB04030);
        if (charge > 0) {
            int cx = event.getResolution().getScaledWidth() / 2;
            int cy = event.getResolution().getScaledHeight() / 2 + 10;
            Gui.drawRect(cx - 10, cy, cx + 10, cy + 2, 0xFF202020);
            Gui.drawRect(cx - 10, cy, cx - 10 + charge, cy + 2, charge >= 20 ? 0xFF60E060 : 0xFFFFFFFF);
        }
        GlStateManager.color(1, 1, 1, 1);
    }
}
