package dev.flyandshock;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.*;
import net.minecraftforge.network.simple.SimpleChannel;

@Mod(FlyAndShock.ID)
public final class FlyAndShock {
    public static final String ID = "flyandshock";
    static final SimpleChannel NET = NetworkRegistry.newSimpleChannel(
        new ResourceLocation(ID, "control"), () -> "8", "8"::equals, "8"::equals);

    enum Action { START, BOOST, RELEASE, PULSE, STOP, DREAD, CLEAR }

    public FlyAndShock() {
        NET.messageBuilder(Action.class, 0, NetworkDirection.PLAY_TO_SERVER)
            .encoder((a, buf) -> buf.writeEnum(a))
            .decoder(buf -> buf.readEnum(Action.class))
            .consumerMainThread((a, ctx) -> {
                ServerPlayer p = ctx.get().getSender();
                if (p == null || !Flight.allowed(p)) return;
                if (a == Action.STOP) Flight.end(p);
                else if (a == Action.PULSE) Pulse.fire(p);
                else if (a == Action.DREAD) Dread.fire(p);
                else if (a == Action.CLEAR) Pulse.clearField(p);
                else Flight.input(p, a);
            }).add();
        NET.messageBuilder(Resume.class, 1, NetworkDirection.PLAY_TO_CLIENT)
            .encoder((r, buf) -> {
                buf.writeDouble(r.velocity.x);
                buf.writeDouble(r.velocity.y);
                buf.writeDouble(r.velocity.z);
            })
            .decoder(buf -> new Resume(new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble())))
            .consumerMainThread((r, ctx) -> ClientControls.resume(r.velocity)).add();
        NET.messageBuilder(Flash.class, 2, NetworkDirection.PLAY_TO_CLIENT)
            .encoder((f, buf) -> {
                buf.writeInt(f.shot);
                buf.writeDouble(f.origin.x);
                buf.writeDouble(f.origin.y);
                buf.writeDouble(f.origin.z);
                buf.writeDouble(f.dir.x);
                buf.writeDouble(f.dir.y);
                buf.writeDouble(f.dir.z);
            })
            .decoder(buf -> new Flash(buf.readInt(),
                    new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()),
                    new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble())))
            .consumerMainThread((f, ctx) -> BeamRenderer.accept(f)).add();
        NET.messageBuilder(Reject.class, 3, NetworkDirection.PLAY_TO_CLIENT)
            .encoder((r, buf) -> {})
            .decoder(buf -> new Reject())
            .consumerMainThread((r, ctx) -> ClientControls.reject()).add();
        NET.messageBuilder(Sphere.class, 4, NetworkDirection.PLAY_TO_CLIENT)
            .encoder((f, buf) -> {
                buf.writeDouble(f.center.x).writeDouble(f.center.y).writeDouble(f.center.z);
                buf.writeVarInt(f.sites.size());
                for (BlockPos pos : f.sites) buf.writeBlockPos(pos);
            })
            .decoder(buf -> {
                Vec3 center = new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
                int count = buf.readVarInt();
                if (count < 0 || count > 60) throw new IllegalArgumentException("Invalid burst count");
                BlockPos[] sites = new BlockPos[count];
                for (int i=0; i<count; i++) sites[i] = buf.readBlockPos();
                return new Sphere(center, List.of(sites));
            })
            .consumerMainThread((f, ctx) -> SphereRenderer.accept(f)).add();
        NET.messageBuilder(AirMask.class, 5, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(AirMask::write)
            .decoder(AirMask::read)
            .consumerMainThread((m, ctx) -> ClientControls.applyAir(m)).add();
    }

    record AirMask(int x, int y, int z, long[] words) {
        void write(FriendlyByteBuf buf) {
            buf.writeInt(x).writeInt(y).writeInt(z);
            for (long word : words) buf.writeLong(word);
        }

        static AirMask read(FriendlyByteBuf buf) {
            int x = buf.readInt(), y = buf.readInt(), z = buf.readInt();
            long[] words = new long[64];
            for (int i=0; i<words.length; i++) words[i] = buf.readLong();
            return new AirMask(x, y, z, words);
        }
    }

    record Sphere(Vec3 center, List<BlockPos> sites) {
        static final int TRAVEL = 16;

        int arrival(int index) {
            double distance = Vec3.atBottomCenterOf(sites.get(index)).distanceTo(center);
            return Math.min(TRAVEL, (int)Math.ceil(distance * TRAVEL / Dread.RADIUS));
        }
    }
    record Reject() {}
    record Flash(int shot, Vec3 origin, Vec3 dir) {}
    record Resume(Vec3 velocity) {}
}
