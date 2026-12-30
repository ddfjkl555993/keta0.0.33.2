package com.whitemode.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.whitemode.Net;
import com.whitemode.WhiteMode;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

@Mod(value = WhiteMode.ID, dist = Dist.CLIENT)
public class WhiteModeClient {
    private static final KeyMapping DIMENSION = key("dimension", GLFW.GLFW_KEY_J);
    private static final KeyMapping SPECIAL = key("special", GLFW.GLFW_KEY_R);
    private static final KeyMapping GUARD = key("block", GLFW.GLFW_KEY_F);
    private static final KeyMapping SIDE = key("side", GLFW.GLFW_KEY_BACKSLASH);
    private static final KeyMapping SUMMON = key("summon", GLFW.GLFW_KEY_O);
    private static boolean guard, wasWhite;
    private static boolean left, right, dash, special;
    private static int guardHeld;
    private static int dashCooldown, leftTicks, specialTicks;
    private static float lockedYaw, lockedPitch;
    private static boolean wasFrozen;

    private static KeyMapping key(String name, int code) {
        return new KeyMapping("key.whitemode." + name, InputConstants.Type.KEYSYM, code, "key.categories.whitemode");
    }

    public WhiteModeClient(IEventBus modBus) {
        modBus.addListener((RegisterKeyMappingsEvent e) -> { e.register(DIMENSION); e.register(SPECIAL); e.register(SIDE); e.register(GUARD); e.register(SUMMON); });
        modBus.addListener((EntityRenderersEvent.RegisterRenderers e) -> e.registerEntityRenderer(WhiteMode.REAPER.get(), ReaperRenderer::new));
        modBus.addListener((RegisterClientExtensionsEvent e) -> e.registerItem(new Extensions(), WhiteMode.SWORD.get()));
        modBus.addListener((EntityRenderersEvent.AddLayers e) -> {
            for (var skin : e.getSkins()) {
                Object renderer = e.getSkin(skin);
                if (renderer instanceof PlayerRenderer player) player.addLayer(new HeartLayer(player));
            }
        });

        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener(WhiteModeClient::beforeTick);
        bus.addListener(WhiteModeClient::tick);
        bus.addListener(WhiteModeClient::beforeMove);
        bus.addListener((ScreenEvent.Opening e) -> {
            if (e.getNewScreen() instanceof DeathScreen && shouldAsk()) e.setNewScreen(new ChoiceScreen());
        });
        bus.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            ClientState.clear(); WorldEffects.clear(); Shatter.reset();
            left = right = dash = special = guard = wasWhite = false;
            guardHeld = 0;
            Flight.reset();
                    });
        // the sword replaces vanilla attacking / using
        bus.addListener((InputEvent.InteractionKeyMappingTriggered e) -> {
            if (holding()) { e.setCanceled(true); e.setSwingHand(false); }
        });
        // time stop: frozen players cannot move, look or scroll
        bus.addListener((InputEvent.MouseScrollingEvent e) -> {
            if (ClientState.local().frozen) e.setCanceled(true);
            else if (ClientState.local().white && Flight.cameraMode == 3 && Minecraft.getInstance().screen == null) {
                Flight.cameraDistance = net.minecraft.util.Mth.clamp(Flight.cameraDistance - e.getScrollDeltaY() * 1.5, 3, 50);
                e.setCanceled(true);
            }
        });
        bus.addListener((MovementInputUpdateEvent e) -> {
            ClientState.Info i = ClientState.local();
            var moves = e.getInput();
            if (i.white && Flight.upsideDown()) moves.leftImpulse = -moves.leftImpulse;
            if (!i.frozen && !(i.white && (i.stabAge < 45 || Strike.active()))) return;
            // held still: by stopped time, in the middle of a thrust, or steered by a moving attack
            var in = e.getInput();
            in.leftImpulse = in.forwardImpulse = 0;
            in.up = in.down = in.left = in.right = in.jumping = in.shiftKeyDown = false;
        });
        bus.addListener(WhiteModeClient::camera);
        bus.addListener(WorldEffects::render);
        bus.addListener(SkyIllusion::render);
        bus.addListener(SkyIllusion::fog);
        // no hurt sound from vanilla in white mode (the server plays its own)
        bus.addListener((net.neoforged.neoforge.client.event.sound.PlaySoundEvent e) -> {
            var level = Minecraft.getInstance().level;
            var sound = e.getSound();
            if (level == null || sound == null || !e.getName().startsWith("entity.player.hurt")) return;
            for (Player p : level.players())
                if (ClientState.get(p.getUUID()).white && p.distanceToSqr(sound.getX(), sound.getY(), sound.getZ()) < 16)
                    e.setSound(null);
        });
        // no inventory screen in white mode
        bus.addListener((ScreenEvent.Opening e) -> {
            if (ClientState.local().white
                    && (e.getNewScreen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen
                    || e.getNewScreen() instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen))
                e.setCanceled(true);
        });
        bus.addListener(WhiteModeClient::debugText);
        bus.addListener((RenderGuiEvent.Post e) -> {
            float partial = e.getPartialTick().getGameTimeDeltaPartialTick(false);
            var g = e.getGuiGraphics();
            if (WorldEffects.flash > 0 && Minecraft.getInstance().screen == null)
                g.fill(0, 0, g.guiWidth(), g.guiHeight(), (int) (WorldEffects.flash * 255) << 24 | 0xFFFFFF);
            hud(g);
            if (Minecraft.getInstance().screen == null) Shatter.draw(e.getGuiGraphics(), partial);
        });
        bus.addListener((ScreenEvent.Render.Post e) -> Shatter.draw(e.getGuiGraphics(), e.getPartialTick()));
        bus.addListener((RenderGuiLayerEvent.Pre e) -> {
            if (!ClientState.local().white) return;
            var name = e.getName();
            if (name.equals(VanillaGuiLayers.CROSSHAIR) && BossLock.away()) e.setCanceled(true);
            if (name.equals(VanillaGuiLayers.PLAYER_HEALTH) || name.equals(VanillaGuiLayers.HOTBAR)
                    || name.equals(VanillaGuiLayers.FOOD_LEVEL) || name.equals(VanillaGuiLayers.ARMOR_LEVEL)
                    || name.equals(VanillaGuiLayers.EXPERIENCE_BAR) || name.equals(VanillaGuiLayers.EXPERIENCE_LEVEL)
                    || name.equals(VanillaGuiLayers.SELECTED_ITEM_NAME)) e.setCanceled(true);
        });
        bus.addListener(WhiteModeClient::beforePlayer);
        bus.addListener((RenderPlayerEvent.Post e) -> {
            ClientState.rendering = null;
            if (pushed) { e.getPoseStack().popPose(); pushed = false; }
        });
        bus.addListener(WhiteModeClient::leftArm);
        bus.addListener((InputEvent.Key e) -> {
            var o = Minecraft.getInstance().options;
            if (e.getAction() > 1) return;
            if (GUARD.matches(e.getKey(), e.getScanCode())) guardKey(e.getAction() == 1);
            if (o.keyUse.matches(e.getKey(), e.getScanCode())) useKey(e.getAction() == 1);
        });
        bus.addListener((InputEvent.MouseButton.Pre e) -> {
            var o = Minecraft.getInstance().options;
            if (GUARD.matchesMouse(e.getButton())) guardKey(e.getAction() == 1);
            if (o.keyUse.matchesMouse(e.getButton())) useKey(e.getAction() == 1);
        });
    }

    private static boolean pushed;

    private static boolean shouldAsk() {
        return ClientState.local().offer;
    }

    static boolean holding() {
        LocalPlayer p = Minecraft.getInstance().player;
        return p != null && ClientState.local().white && p.getMainHandItem().is(WhiteMode.SWORD.get());
    }

    private static boolean canAct() {
        Minecraft mc = Minecraft.getInstance();
        return holding() && mc.screen == null && mc.player.isAlive() && !ClientState.local().frozen;
    }

    private static void guardKey(boolean down) {
        if (down && !guard && canAct()) { guard = true; send(Net.GUARD_DOWN); }
        else if (!down && guard) { guard = false; send(Net.GUARD_UP); }
    }

    private static void useKey(boolean down) {
        if (down && !right && canAct() && !SPECIAL.isDown()) { right = true; send(Net.RIGHT_DOWN); }
        else if (!down && right) { right = false; send(Net.RIGHT_UP); }
    }

    /** Tells the server where the red dot points. */
    private static void sendAim(Minecraft mc) {
        Vec3 from = mc.player.getEyePosition(), dir = mc.player.getLookAngle();
        if (Flight.cameraMode == 3) {
            var camera = mc.gameRenderer.getMainCamera();
            from = camera.getPosition();
            var look = camera.getLookVector();
            dir = new Vec3(look.x(), look.y(), look.z());
        }
        Vec3 locked = BossLock.point();
        if (locked != null) dir = locked.subtract(from).normalize();
        PacketDistributor.sendToServer(new Net.Input(Net.AIM_POS, from));
        PacketDistributor.sendToServer(new Net.Input(Net.AIM_DIR, dir));
    }

    /** Red aiming dot of the fourth view, and the red circle around the locked enemy. */
    private static void aimMarks(GuiGraphics g, ClientState.Info i) {
        Minecraft mc = Minecraft.getInstance();
        int cx = g.guiWidth() / 2, cy = g.guiHeight() / 2;
        int[] off = BossLock.frame(mc, g.guiWidth(), g.guiHeight());
        if ((Flight.cameraMode == 3 || BossLock.away()) && mc.screen == null) {
            dot(g, cx + off[0], cy + off[1], 2, 0xB0000000);
            dot(g, cx + off[0], cy + off[1], 1, 0xFFFF1818);
        }
        if (!i.locked) return;
        net.minecraft.world.entity.Entity target = null;
        double nearest = 36;
        for (var e : mc.level.entitiesForRendering()) {
            double d = e.getBoundingBox().getCenter().distanceToSqr(i.lockPos);
            if (e != mc.player && e instanceof net.minecraft.world.entity.LivingEntity && d < nearest) {
                nearest = d;
                target = e;
            }
        }
        Vec3 centre = target != null ? target.getBoundingBox().getCenter() : i.lockPos;
        double size = target != null ? Math.max(target.getBbHeight(), target.getBbWidth()) * .75 : 1.5;
        float[] a = WorldEffects.project(centre, g.guiWidth(), g.guiHeight());
        var up = mc.gameRenderer.getMainCamera().getUpVector();
        float[] b = WorldEffects.project(centre.add(up.x() * size, up.y() * size, up.z() * size), g.guiWidth(), g.guiHeight());
        if (a == null || b == null) return;
        double radius = Math.max(9, Math.hypot(a[0] - b[0], a[1] - b[1]));
        for (int k = 0; k < 120; k++) {
            double angle = Math.PI * 2 * k / 120;
            int x = (int) Math.round(a[0] + Math.cos(angle) * radius), y = (int) Math.round(a[1] + Math.sin(angle) * radius);
            g.fill(x - 1, y - 1, x + 1, y + 1, 0xFFFF1010);
        }
    }

    private static void send(int code) { PacketDistributor.sendToServer(new Net.Input(code)); }

    private static void beforeTick(ClientTickEvent.Pre event) {
        // F is the guard now: the sword never swaps to the other hand
        if (holding()) while (Minecraft.getInstance().options.keySwapOffhand.consumeClick()) { }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        boolean frozen = ClientState.local().frozen;
        if (frozen) {
            if (!wasFrozen) { lockedYaw = mc.player.getYRot(); lockedPitch = mc.player.getXRot(); }
            KeyMapping.releaseAll();
            if (mc.screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen) mc.setScreen(null);
        }
        wasFrozen = frozen;
        if (ClientState.local().white) {
            if (!wasWhite) { Flight.cameraMode = mc.options.getCameraType().ordinal(); wasWhite = true; }
            while (mc.options.keyTogglePerspective.consumeClick()) Flight.cycleCamera(mc);
            while (mc.options.keyInventory.consumeClick()) { }
            while (SIDE.consumeClick()) Flight.cameraSide = -Flight.cameraSide;
        } else if (wasWhite) {
            wasWhite = false;
            Flight.reset();
        }
        // Q is a skill here, so vanilla must not try to drop or swap the sword
        if (holding()) {
            while (mc.options.keyDrop.consumeClick()) { }
            while (mc.options.keySwapOffhand.consumeClick()) { }
        }
    }

    private static void camera(ViewportEvent.ComputeCameraAngles e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        var rotation = Flight.cameraRotation(mc);
        if (rotation != null) {
            float[] a = Flight.angles(rotation);
            e.setYaw(a[0]);
            e.setPitch(a[1]);
            e.setRoll(a[2]);
        }
        if (wasFrozen && ClientState.local().frozen && !ClientState.local().white) {
            mc.player.setYRot(lockedYaw);
            mc.player.setXRot(lockedPitch);
            e.setYaw(lockedYaw);
            e.setPitch(lockedPitch);
        }
    }

    private static void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.isPaused()) return;
        WorldEffects.tick();
        Shatter.tick();
        if (mc.screen instanceof DeathScreen && shouldAsk()) mc.setScreen(new ChoiceScreen());

        ClientState.Info me = ClientState.local();
        while (SUMMON.consumeClick()) if (mc.screen == null) mc.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(yes -> {
            if (yes) send(Net.BOSS_TOGGLE);
            mc.setScreen(null);
        }, net.minecraft.network.chat.Component.literal("The World Ender"),
                net.minecraft.network.chat.Component.literal("Summon her? If she is already here, this removes her.")));
        while (DIMENSION.consumeClick()) if (me.white && mc.screen == null && !me.frozen) mc.setScreen(new DimensionScreen());

        boolean active = holding() && mc.screen == null && mc.player.isAlive() && !me.frozen;
        boolean r = active && SPECIAL.isDown();
        boolean l = active && (!dash || r) && mc.options.keyAttack.isDown(); // no thrusting mid-dash, but R may still be fired
        Strike.tick(mc, active && mc.options.keyAttack.isDown());
        // a fresh press with W A S D held is a moving attack, never a thrust
        if (l && !left && !r && !dash && !Strike.used() && Strike.moving(mc)) Strike.press(mc);
        if (Strike.used()) l = false;
        boolean d = active && mc.options.keySprint.isDown() && (dash || dashCooldown == 0);
        // guard and right click are read from the raw events (so fast taps are never lost)
        if (guard && !active) { guard = false; send(Net.GUARD_UP); }
        if (right && (!active || r)) { right = false; send(Net.RIGHT_UP); }
        // R goes first so that a click on the same tick counts as target locking
        if (r != special) { special = r; specialTicks = 0; send(r ? Net.SPECIAL_DOWN : Net.SPECIAL_UP); }
        if (active) sendAim(mc); // skills end exactly where the crosshair points
        guardHeld = guard ? guardHeld + 1 : 0;
        if (l != left) {
            left = l;
            if (l) { leftTicks = 0; send(Net.LEFT_DOWN); }
            else PacketDistributor.sendToServer(new Net.Input(Net.LEFT_UP, new Vec3(leftTicks, Strike.moving(mc) ? 1 : 0, 0)));
        }
        if (left) leftTicks++;
        if (special) specialTicks++;
        if (d != dash) {
            dash = d;
            send(d ? Net.DASH_DOWN : Net.DASH_UP);
            if (d) { // the held direction is chosen at the moment of the press, otherwise straight ahead
                int f = (mc.options.keyUp.isDown() ? 1 : 0) - (mc.options.keyDown.isDown() ? 1 : 0);
                int s = (mc.options.keyRight.isDown() ? 1 : 0) - (mc.options.keyLeft.isDown() ? 1 : 0);
                Flight.heading = f == 0 && s == 0 ? 0 : Math.toDegrees(Math.atan2(s, f));
            }
            if (!d) {
                dashCooldown = 20;
                mc.player.setForcedPose(null);
                mc.player.setDeltaMovement(mc.player.getDeltaMovement().scale(.12));
            }
        }
        if (dashCooldown > 0) dashCooldown--;
        me.dashing = dash;
        if (dash) {
            if (mc.player.tickCount % 5 == 0)
                WorldEffects.add(new Net.Fx(Net.FX_TURN, mc.player.getUUID(), mc.player.position().add(0, 1, 0),
                        java.util.List.of(mc.player.getDeltaMovement().normalize()), 1), true);
        }

        for (Player p : mc.level.players()) {
            ClientState.Info info = ClientState.get(p.getUUID());
            if (info.guardAnim > 0) info.guardAnim--;
            info.swingAge++;
            info.punchAge++;
            info.parryAge++;
            info.guardTicks = info.action == Net.GUARD ? info.guardTicks + 1 : 0;
            info.stabAge++;
            info.spinAge++;
            Flight.animate(p, info);
            if (info.white) p.hurtTime = 0; // no red flash, no flinch
            if (info.action == Net.AIM) {
                info.trail.addLast(p.getLookAngle());
                while (info.trail.size() > 8) info.trail.removeFirst();
            } else info.trail.clear();
            // glass beads stay where they were born; hidden from your own first person view
            if (!info.white || !p.isAlive() || (p == mc.player && mc.options.getCameraType().isFirstPerson())) continue;
            if (p.tickCount % 2 == 0) WorldEffects.aura(p.position());
            if (p.tickCount % 10 == 0) WorldEffects.aura(p.position());
        }
    }

    /** Runs right before the player moves, so the path is already open when the movement happens. */
    private static void beforeMove(PlayerTickEvent.Pre e) {
        Minecraft mc = Minecraft.getInstance();
        if (e.getEntity() == mc.player && ClientState.local().white) Flight.move(mc, dash);
    }

    private static void debugText(CustomizeGuiOverlayEvent.DebugText e) {
        Minecraft mc = Minecraft.getInstance();
        int zone = ClientState.local().zone;
        if (zone == 0 || mc.player == null) return;
        String y = zone == 1 ? "9999+" : "??????";
        var lines = e.getLeft();
        for (int k = 0; k < lines.size(); k++) {
            String line = lines.get(k);
            if (line.startsWith("XYZ:"))
                lines.set(k, String.format("XYZ: %.3f / %s / %.3f", mc.player.getX(), y, mc.player.getZ()));
            else if (line.startsWith("Block:"))
                lines.set(k, "Block: " + mc.player.getBlockX() + " " + y + " " + mc.player.getBlockZ());
        }
    }

    /** First person view of the second hand on the sword while guarding low. */
    private static void leftArm(RenderHandEvent e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || e.getHand() != InteractionHand.MAIN_HAND) return;
        ClientState.Info i = ClientState.local();
        boolean helping = i.guardAnim > 0 && i.low(); // second hand on the sword
        if (!i.white || !helping) return;
        if (mc.getEntityRenderDispatcher().getRenderer(mc.player) instanceof PlayerRenderer renderer) {
            PoseStack pose = e.getPoseStack();
            pose.pushPose();
            pose.translate(-.3f, -.2f, -.35f);
            pose.mulPose(Axis.XP.rotationDegrees(-90)); // arm points forward
            pose.translate(-.37f, -.62f, 0);
            renderer.renderLeftHand(pose, e.getMultiBufferSource(), e.getPackedLight(), mc.player);
            pose.popPose();
        }
    }

    private static void beforePlayer(RenderPlayerEvent.Pre e) {
        Player p = e.getEntity();
        ClientState.rendering = p;
        pushed = false;
        ClientState.Info i = ClientState.get(p.getUUID());
        if (!i.white) return;
        p.hurtTime = 0;
        PoseStack pose = e.getPoseStack();
        pose.pushPose();
        pushed = true;
        float bodyYaw = net.minecraft.util.Mth.rotLerp(e.getPartialTick(), p.yBodyRotO, p.yBodyRot);
        pose.translate(0, .9, 0);
        pose.mulPose(Flight.bodyRotation(i, e.getPartialTick()));
        float since = i.spinAge + e.getPartialTick();
        if (i.swipeSide != 0) {
            if (i.spinAge < 12) { // wound back to one side, thrown across to the other, then settling
                float p = Math.min(1, since / 7), q = 1 - (1 - p) * (1 - p) * (1 - p);
                float settle = Math.max(0, Math.min(1, (since - 8) / 4));
                pose.mulPose(Axis.YP.rotationDegrees(i.swipeSide * (70 - 140 * q) * (1 - settle)));
            }
        } else if (i.spinAge < 6) pose.mulPose(Axis.YP.rotationDegrees(360 * i.spinTurns * since / 6)); // the return blow spins
        pose.mulPose(Axis.YP.rotationDegrees(bodyYaw)); // cancels the vanilla body yaw
        pose.translate(0, -.9, 0);
    }

    private static void dot(GuiGraphics g, int x, int y, int size, int color) {
        g.fill(x - size, y - size + 1, x + size + 1, y + size, color);
        g.fill(x - size + 1, y - size, x + size, y + size + 1, color);
    }

    private static void markers(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        int w = g.guiWidth(), h = g.guiHeight();
        for (Net.Dot d : ClientState.dots) {
            var entity = mc.level.getEntity(d.entity());
            Vec3 at = entity != null ? entity.getBoundingBox().getCenter() : d.pos();
            float[] s = WorldEffects.project(at, w, h);
            if (s == null || s[0] < 0 || s[0] > w || s[1] < 0 || s[1] > h) continue;
            int x = (int) s[0], y = (int) s[1];
            if (d.type() == 3) { dot(g, x, y, 3, 0xFFFF2020); dot(g, x, y, 1, 0xFF000000); }
            else dot(g, x, y, 1, d.type() == 2 ? 0xFFFF3030 : d.type() == 1 ? 0xFFFF9A20 : 0xFF30E050);
        }
    }

    private static void hud(GuiGraphics g) {
        ClientState.Info i = ClientState.local();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        if (i.white && !mc.options.hideGui) markers(g);
        if (WorldEffects.crackTicks > 0)
            ScreenCrack.draw(g, Math.min(1, WorldEffects.crackTicks / 10f));
        if (!i.white || mc.options.hideGui) return;
        aimMarks(g, i);
        // wide health bar where the hotbar used to be
        int x = g.guiWidth() / 2 - 100, y = g.guiHeight() - 20;
        float ratio = Math.min(1, mc.player.getHealth() / 10000f);
        g.fill(x - 1, y - 1, x + 201, y + 13, 0xC0FFFFFF);
        g.fill(x, y, x + 200, y + 12, 0xD0000000);
        g.fill(x + 1, y + 1, x + 1 + (int) (198 * ratio), y + 11, 0xFFCFE8FF);
        g.fill(x + 1, y + 1, x + 1 + (int) (198 * ratio), y + 4, 0xFFFFFFFF);
        String hp = (int) Math.ceil(mc.player.getHealth()) + " / 10000 HP";
        g.drawString(mc.font, hp, g.guiWidth() / 2 - mc.font.width(hp) / 2, y - 11, 0xFFFFFF);
        g.drawString(mc.font, "Shield " + i.shield + " / 3000", 8, 8, i.shield > 0 ? 0xBFE8FF : 0xFF5555);
        g.drawString(mc.font, i.specialCd > 0 ? "R: " + (i.specialCd + 19) / 20 + "s" : "R: ready", 8, 20, 0xFF7777);
        // charge bar under the crosshair
        float charge = special ? specialTicks / 24f : left && leftTicks > 4 ? leftTicks / 20f : 0;
        if (charge > 0) {
            int cx = g.guiWidth() / 2 - 20, cy = g.guiHeight() / 2 + 12;
            g.fill(cx, cy, cx + 40, cy + 3, 0x80000000);
            g.fill(cx, cy, cx + (int) (40 * Math.min(1, charge)), cy + 3, charge >= 1 ? 0xFFFF2030 : 0xFFFFFFFF);
        }
    }

    private static final class Extensions implements IClientItemExtensions {
        private SwordRenderer renderer;

        @Override
        public BlockEntityWithoutLevelRenderer getCustomRenderer() {
            if (renderer == null) renderer = new SwordRenderer();
            return renderer;
        }

        private static Vector3f v(float x, float y, float z) { return new Vector3f(x, y, z); }

        /** Puts the grip at one point in front of the camera and the tip exactly on another. */
        private static boolean place(PoseStack pose, Vector3f grip, Vector3f tip) {
            Vector3f toTip = new Vector3f(tip).sub(grip);
            float scale = toTip.length() / SwordRenderer.TIP;
            pose.translate(grip.x, grip.y, grip.z);
            pose.mulPose(new Quaternionf().rotationTo(new Vector3f(0, 1, 0), toTip.normalize()));
            pose.scale(scale, scale, scale);
            SwordRenderer.handPosed = true;
            return true;
        }

        @Override
        public boolean applyForgeHandTransform(PoseStack pose, LocalPlayer player, HumanoidArm arm, ItemStack stack,
                                               float partial, float equip, float swing) {
            ClientState.Info i = ClientState.get(player.getUUID());
            float side = arm == HumanoidArm.RIGHT ? 1 : -1;
            SwordRenderer.handPosed = false;
            Vector3f centre = new Vector3f(0, 0, -2.1f);
            if (i.dashing && i.swingAge >= 8) // held low at the right side, blade hanging down and a little forward
                return place(pose, new Vector3f(.55f * side, -.25f, -.7f), new Vector3f(.62f * side, -1.5f, -1.25f));
            if (i.parryAge < 8) { // the parry flick: the blade snaps flat across the view
                float k = Math.min(1, (i.parryAge + partial) / 2.5f);
                return place(pose, new Vector3f(.5f * side, -.4f + .22f * k, -.7f),
                        new Vector3f((.2f - .85f * k) * side, -.6f + .66f * k, -1.0f));
            }
            if (i.action == Net.GUARD && i.guardAnim == 0) {
                // raise the blade from the lower right across the crosshair to the upper left
                float up = Math.min(1, (i.guardTicks + partial) / 5f);
                return place(pose, new Vector3f(.5f * side, -.4f, -.75f),
                        new Vector3f((.5f - 1.15f * up) * side, -1f + 1.5f * up + .9f * up * (1 - up), -1.2f));
            }
            if (i.action == Net.R_CHARGE) // upright in front of the left eye, orb low on the left
                return place(pose, new Vector3f(-.3f, -.42f, -.8f), new Vector3f(-.24f, .75f, -1.1f));
            if (i.action == Net.R_LOCK) // hilt up on the left, tip on the target
                return place(pose, new Vector3f(-.42f, .2f, -.65f), centre);
            if (i.action == Net.AIM) return place(pose, new Vector3f(.3f * side, -.35f, -.6f), centre);
            if (i.stabAge < 45) { // rush, draw back, then drive the blade in
                float t = i.stabAge + partial;
                if (t < 6) return place(pose, new Vector3f(.3f * side, -.35f, -.6f), centre);
                if (t < 24) {
                    float back = Math.min(1, (t - 6) / 8f);
                    return place(pose, new Vector3f(.3f * side + .15f * back, -.35f, -.6f + .35f * back),
                            new Vector3f(0, -.02f, -1.6f));
                }
                float in = Math.min(1, (t - 24) / 2f);
                return place(pose, new Vector3f(.45f * side - .35f * in, -.35f + .13f * in, -.25f - .9f * in),
                        new Vector3f(0, 0, -1.6f - 1.4f * in));
            }
            if (i.swingAge < 20) { // rapid slashes: alternate sides, tip passes through the crosshair
                float p = Math.min(1, (i.swingAge + partial) / 4f);
                float from = i.swingSide * (1 - 2 * p);
                float tilt = (float) Math.toRadians(i.swingTilt);
                float cos = (float) Math.cos(tilt), sin = (float) Math.sin(tilt);
                return place(pose, new Vector3f(from * .75f * cos, -.35f + from * .35f * sin, -.6f),
                        new Vector3f(from * 3.0f * cos, from * 1.6f * sin, -2.1f)); // screen edge to screen edge
            }
            if (i.guardAnim > 0) {
                float t = Math.min(1, (8 - i.guardAnim + partial) / 8f);
                float push = (float) Math.sin(Math.PI * t);
                float wave = (float) Math.sin(t * Math.PI * 2);
                float s = side;
                Vector3f grip, tip;
                switch (i.guardPose()) {
                    case 0 -> { grip = v(s * (.35f - wave * .2f), -.35f, -.75f); tip = v(s * (.35f - wave * .8f), .55f, -1.1f); }
                    case 1 -> { grip = v(s * .5f, -.1f + wave * .25f, -.75f); tip = v(-s * .55f, -.05f - wave * .35f, -1.1f); }
                    case 2 -> { grip = v(s * (.45f - t * .7f), .3f - t * .6f, -.8f); tip = v(s * (-.4f + t * .9f), .35f - t * .2f, -1.1f); }
                    case 3 -> { grip = v(s * .55f, .28f + push * .08f, -.8f); tip = v(-s * .6f, .3f + push * .08f, -1.0f); }
                    case 4 -> { grip = v(s * .3f, -.55f + t * .35f, -.75f); tip = v(s * (.7f - t * 1.2f), -.3f + t * .9f, -1.1f); }
                    case 5 -> { grip = v(s * .65f, -.4f, -.5f); tip = v(s * (.9f - push * .5f), -.2f + push * .2f, .3f - (1 - push) * 1.5f); }
                    case 6 -> { grip = v(s * .5f, .45f, -.6f); tip = v(s * (.2f - push * .5f), .55f, .2f - (1 - push) * 1.5f); }
                    case 7 -> { grip = v(s * .7f, -.05f, -.55f);
                        tip = v(s * (.7f + (float) Math.cos(t * 6.28f) * .6f), -.05f + (float) Math.sin(t * 6.28f) * .6f, -.7f); }
                    case 8 -> { grip = v(s * .42f, -.22f, -.8f + push * .12f); tip = v(-s * .55f, -.12f, -.95f + push * .12f); }
                    case 9 -> { grip = v(s * .45f, .22f, -.75f + push * .1f); tip = v(-s * .5f, .34f, -.9f); }
                    case 10 -> { grip = v(s * .25f, .5f, -.6f); tip = v(-s * .2f, .6f, .1f - (1 - push) * 1.2f); }
                    default -> { grip = v(s * .55f, -.45f, -.5f); tip = v(-s * .1f, -.5f, -.3f - (1 - push) * .9f); }
                }
                return place(pose, grip, tip);
            }
            return false;
        }
    }
}
