package dev.flyandshock;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;
import static dev.flyandshock.FlyAndShock.*;

@Mod.EventBusSubscriber(modid = ID, value = Dist.CLIENT)
public final class ClientControls {
    private static final KeyMapping PULSE = new KeyMapping("key.flyandshock.pulse", GLFW.GLFW_KEY_R, "category.flyandshock");
    private static final KeyMapping DREAD = new KeyMapping("key.flyandshock.dread", GLFW.GLFW_KEY_G, "category.flyandshock");
    private static boolean held, boosting, cancelled, wasFlying, wasGrounded;
    private static LocalPlayer last;
    private static final Controls controls = new Controls();

    @Mod.EventBusSubscriber(modid = ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static class Keys {
        @SubscribeEvent
        public static void register(RegisterKeyMappingsEvent e) { e.register(PULSE); e.register(DREAD); }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent e) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (e.phase == TickEvent.Phase.START) {
            wasFlying = p != null && p.getAbilities().flying;
            wasGrounded = p == null || p.isOnGround();
            return;
        }
        if (last != p) { last = p; cancelled = false; controls.reset(); held = boosting = false; }
        boolean dread = false;
        while (DREAD.consumeClick()) dread = true;
        if (p == null || !Flight.allowed(p)) {
            controls.reset();
            held = boosting = false;
            while (PULSE.consumeClick()) { /* Discard queued presses outside survival. */ }
            return;
        }
        if (dread && mc.screen == null) NET.sendToServer(Action.DREAD);
        boolean clicked = false;
        while (PULSE.consumeClick()) clicked = true;
        if (mc.screen == null && controls.fire(p.tickCount, clicked || PULSE.isDown()))
            NET.sendToServer(Action.PULSE);

        boolean jump = mc.screen == null && p.input.jumping;
        // Vanilla has already processed the key this tick. Do not reuse either
        // edge of a native flight toggle as a new request to start gliding.
        boolean flying = p.getAbilities().flying;
        boolean glider = Flight.equippedGlider(p);
        if (wasFlying || !Controls.modFlight(flying, glider)) {
            Flight.end(p);
            controls.clearTaps();
            held = jump;
            boosting = false;
            cancelled = true;
            return;
        }
        boolean pressed = jump && !held;
        boolean active = Flight.active(p);
        boolean start = !active && Controls.start(pressed, wasGrounded, wasFlying, flying, glider)
                && Flight.canStart(p);
        if (controls.cancel(p.tickCount, active, pressed)) {
            cancelled = true;
            NET.sendToServer(Action.STOP);
            Flight.end(p);
            boosting = false;
        } else if (start) {
            cancelled = false;
            NET.sendToServer(Action.START);
            Flight.begin(p);
        }
        // A tap opens the glide. Only a continued press engages propulsion.
        boolean thrust = Flight.active(p) && jump && held;
        if (thrust != boosting || (thrust && p.tickCount % 10 == 0)) {
            NET.sendToServer(thrust ? Action.BOOST : Action.RELEASE);
            Flight.boost(p, thrust);
        }
        boosting = thrust;
        held = jump;
    }

    static void reject() {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) Flight.end(p);
    }

    static void resume(Vec3 v) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null && Flight.available(p) && !cancelled) Flight.resume(p, v);
    }
}
