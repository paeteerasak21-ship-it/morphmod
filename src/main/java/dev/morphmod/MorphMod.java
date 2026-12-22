package dev.morphmod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public class MorphMod implements ModInitializer {
    private static final double REACH = 20.0;

    /** yOffset lifts the model; followYaw = turn with the player */
    private record Morph(double yOffset, boolean followYaw) {}

    private final Map<UUID, Morph> morphs = new HashMap<>();

    private static final int WARP_TICKS = 10;
    private static final String[] COLORS = {"grass_block", "dirt", "lapis_block", "moss_block", "coal_block"};

    private static final class Warp {
        final ServerLevel level;
        final Vec3 from;
        final Vec3 to;
        int age;

        Warp(ServerLevel level, Vec3 from, Vec3 to) {
            this.level = level;
            this.from = from;
            this.to = to;
        }
    }

    private final Set<UUID> swarms = new HashSet<>();
    private final Map<UUID, Vec3> lastPos = new HashMap<>();
    private final Map<UUID, Double> stride = new HashMap<>();
    private final Map<UUID, Warp> warps = new HashMap<>();

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.serverboundPlay().register(ActionPayload.TYPE, ActionPayload.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(ActionPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            switch (payload.action()) {
                case 0 -> {
                    revert(player.level().getServer(), player.getUUID());
                    message(player, "ปิดโหมดแปลงร่าง");
                }
                case 1 -> {
                    // mode on starts in swarm form right away
                    if (!swarms.contains(player.getUUID())) toggleSwarm(player);
                }
                case 2 -> morph(player);
                case 3 -> toggleSwarm(player);
                case 4 -> startWarp(player);
                case 5 -> squeeze(player);
                default -> {}
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(this::tick);
        ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) -> revert(server, handler.player.getUUID()));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            for (UUID id : new ArrayList<>(morphs.keySet())) revert(server, id);
            for (UUID id : new ArrayList<>(swarms)) revert(server, id);
        });
    }

    private void morph(ServerPlayer player) {
        ServerLevel level = player.level();
        MinecraftServer server = level.getServer();
        Vec3 from = player.getEyePosition();
        Vec3 to = from.add(player.getViewVector(1.0f).scale(REACH));

        HitResult blockHit = player.pick(REACH, 1.0f, false);
        double best = blockHit.getType() == HitResult.Type.BLOCK
                ? from.distanceToSqr(blockHit.getLocation()) : REACH * REACH;

        Entity target = null;
        List<Entity> nearby = level.getEntities(player, player.getBoundingBox().inflate(REACH),
                e -> (e instanceof LivingEntity || e instanceof ItemEntity)
                        && !(e instanceof Player)
                        && !e.entityTags().contains("morphmod"));
        for (Entity e : nearby) {
            var hit = e.getBoundingBox().inflate(0.15).clip(from, to);
            if (hit.isPresent() && from.distanceToSqr(hit.get()) < best) {
                best = from.distanceToSqr(hit.get());
                target = e;
            }
        }

        UUID id = player.getUUID();
        String tag = tag(id);
        String common = "Tags:[\"morphmod\",\"" + tag + "\"]";
        String summon;
        double yOffset = 0;
        double scale;
        boolean followYaw = true;

        if (target instanceof ItemEntity item) {
            String itemId = BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).toString();
            summon = "minecraft:item_display ~ ~ ~ {" + common
                    + ",teleport_duration:2,item:{id:\"" + itemId + "\",count:1}}";
            yOffset = 0.3;
            scale = 0.3;
        } else if (target != null) {
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString();
            summon = type + " ~ ~ ~ {" + common
                    + ",NoAI:1b,Silent:1b,Invulnerable:1b,NoGravity:1b,PersistenceRequired:1b}";
            scale = Math.max(0.25, Math.min(3.0, target.getBbHeight() / 1.8));
        } else if (blockHit.getType() == HitResult.Type.BLOCK) {
            BlockState state = level.getBlockState(((BlockHitResult) blockHit).getBlockPos());
            summon = "minecraft:block_display ~ ~ ~ {" + common
                    + ",teleport_duration:2,block_state:" + NbtUtils.writeBlockState(state)
                    + ",transformation:{translation:[-0.5f,0f,-0.5f],left_rotation:[0f,0f,0f,1f],"
                    + "right_rotation:[0f,0f,0f,1f],scale:[1f,1f,1f]}}";
            scale = 0.5;
            followYaw = false;
        } else {
            if (!swarms.contains(id)) toggleSwarm(player);
            return;
        }

        revert(server, id);
        run(level, "team add morphmod");
        run(level, "team modify morphmod collisionRule never");
        run(level, "team join morphmod " + id);
        run(level, "execute at " + id + " run summon " + summon);
        run(level, "team join morphmod @e[tag=" + tag + "]");
        run(level, "effect give " + id + " minecraft:invisibility infinite 0 true");
        run(level, "attribute " + id + " minecraft:scale base set "
                + String.format(Locale.ROOT, "%.2f", scale));
        run(level, "attribute " + id + " minecraft:fall_damage_multiplier base set 0");
        run(level, "execute at " + id + " run particle minecraft:poof ~ ~0.5 ~ 0.3 0.5 0.3 0.05 40");
        morphs.put(id, new Morph(yOffset, followYaw));
        message(player, "แปลงร่างแล้ว!");
    }

    private void toggleSwarm(ServerPlayer player) {
        UUID id = player.getUUID();
        ServerLevel level = player.level();
        if (swarms.contains(id)) {
            revert(level.getServer(), id);
            message(player, "กลับร่างเดิม");
            return;
        }
        revert(level.getServer(), id);
        run(level, "effect give " + id + " minecraft:invisibility infinite 0 true");
        run(level, "attribute " + id + " minecraft:scale base set 0.4");
        run(level, "attribute " + id + " minecraft:fall_damage_multiplier base set 0");
        swarms.add(id);
        message(player, "ร่างก้อนอนุภาค");
    }

    private void squeeze(ServerPlayer player) {
        UUID id = player.getUUID();
        if (!swarms.contains(id) && !morphs.containsKey(id)) return;
        ServerLevel level = player.level();
        double yaw = Math.toRadians(player.getYRot());
        // the cardinal direction the player is facing
        double fx = -Math.sin(yaw);
        double fz = Math.cos(yaw);
        Vec3 dir = Math.abs(fx) > Math.abs(fz)
                ? new Vec3(Math.signum(fx), 0, 0) : new Vec3(0, 0, Math.signum(fz));

        boolean thin = false;
        for (double d = 0.0; d <= 0.6; d += 0.2) {
            Vec3 p = player.position().add(dir.scale(d));
            Block block = level.getBlockState(BlockPos.containing(p.x, p.y + 0.2, p.z)).getBlock();
            if (block instanceof IronBarsBlock || block instanceof FenceBlock
                    || block instanceof FenceGateBlock || block instanceof DoorBlock) {
                thin = true;
                break;
            }
        }
        if (!thin) return;

        for (double d = 0.5; d <= 1.6; d += 0.1) {
            Vec3 step = dir.scale(d);
            if (level.noCollision(player, player.getBoundingBox().move(step))) {
                Vec3 to = player.position().add(step);
                run(level, String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", id, to.x, to.y, to.z));
                return;
            }
        }
    }

    private void startWarp(ServerPlayer player) {
        if (warps.containsKey(player.getUUID())) return;
        HitResult hit = player.pick(48.0, 1.0f, false);
        if (hit.getType() != HitResult.Type.BLOCK) {
            message(player, "ไกลเกินไป ชี้ที่พื้นหรือกำแพง");
            return;
        }
        BlockHitResult block = (BlockHitResult) hit;
        BlockPos pos = block.getBlockPos().relative(block.getDirection());
        ServerLevel level = player.level();
        if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                || !level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()) {
            pos = block.getBlockPos().above();
            if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                    || !level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()) {
                message(player, "ตรงนั้นแคบเกินไป");
                return;
            }
        }
        warps.put(player.getUUID(),
                new Warp(level, player.position(), new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5)));
    }

    private void tickWarps(MinecraftServer server) {
        for (UUID id : new ArrayList<>(warps.keySet())) {
            Warp w = warps.get(id);
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || !player.isAlive() || player.level() != w.level) {
                warps.remove(id);
                continue;
            }
            double t = ++w.age / (double) WARP_TICKS;
            Vec3 p = w.from.add(w.to.subtract(w.from).scale(t));
            double arc = Math.sin(t * Math.PI) * 2.0;
            for (int i = 0; i < COLORS.length; i++) {
                particle(w.level, COLORS[i], p.add(0, 0.6 + arc, 0), 0.35, 12);
            }
            if (w.age >= WARP_TICKS) {
                run(w.level, String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", id, w.to.x, w.to.y, w.to.z));
                warps.remove(id);
            }
        }
    }

    /** Particles in the shape of a player; arms and legs swing while moving. */
    private void drawSwarm(ServerPlayer player) {
        ServerLevel level = player.level();
        UUID id = player.getUUID();
        Vec3 pos = player.position();
        Vec3 last = lastPos.put(id, pos);
        double moved = last == null ? 0 : Math.min(1.0, Math.hypot(pos.x - last.x, pos.z - last.z));
        double phase = stride.merge(id, moved * 3.0, Double::sum);
        double swing = moved > 0.01 ? Math.sin(phase) * 0.7 : 0;
        double yaw = Math.toRadians(player.getYRot());

        // head: hair on top, skin below
        for (double x : new double[] {-0.13, 0.13}) {
            for (double z : new double[] {-0.13, 0.13}) {
                part(level, pos, yaw, "stripped_jungle_log", x, 1.50, z);
                part(level, pos, yaw, "dark_oak_planks", x, 1.73, z);
            }
        }
        // body
        for (double y = 0.82; y <= 1.33; y += 0.17) {
            for (double x : new double[] {-0.14, 0.0, 0.14}) {
                part(level, pos, yaw, "cyan_wool", x, y, 0);
            }
        }
        // arms and legs hang from shoulder (1.38) and hip (0.72)
        for (int side : new int[] {-1, 1}) {
            for (int i = 0; i < 5; i++) {
                double len = i * 0.16;
                double a = swing * side;
                part(level, pos, yaw, i < 2 ? "cyan_wool" : "stripped_jungle_log",
                        side * 0.34, 1.38 - len * Math.cos(a), -len * Math.sin(a));
                part(level, pos, yaw, i < 4 ? "blue_wool" : "gray_wool",
                        side * 0.11, 0.72 - len * Math.cos(a), len * Math.sin(a));
            }
        }
    }

    /** x = sideways, z = forward, relative to where the player is facing. */
    private static void part(ServerLevel level, Vec3 base, double yaw, String block,
            double x, double y, double z) {
        Vec3 p = base.add(x * Math.cos(yaw) - z * Math.sin(yaw), y, x * Math.sin(yaw) + z * Math.cos(yaw));
        particle(level, block, p, 0.03, 3);
    }

    private static void particle(ServerLevel level, String block, Vec3 p, double spread, int count) {
        run(level, String.format(Locale.ROOT,
                "particle minecraft:block{block_state:\"minecraft:%s\"} %.3f %.3f %.3f %.2f %.2f %.2f 0 %d",
                block, p.x, p.y, p.z, spread, spread, spread, count));
    }

    private void tick(MinecraftServer server) {
        tickWarps(server);
        for (UUID id : new ArrayList<>(swarms)) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || !player.isAlive()) {
                revert(server, id);
                continue;
            }
            drawSwarm(player);
        }
        for (UUID id : new ArrayList<>(morphs.keySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || !player.isAlive()) {
                revert(server, id);
                continue;
            }
            Morph m = morphs.get(id);
            run(player.level(), String.format(Locale.ROOT, "tp @e[tag=%s] %.3f %.3f %.3f %.1f 0",
                    tag(id), player.getX(), player.getY() + m.yOffset(), player.getZ(),
                    m.followYaw() ? player.getYRot() : 0f));
        }
    }

    private void revert(MinecraftServer server, UUID id) {
        morphs.remove(id);
        swarms.remove(id);
        lastPos.remove(id);
        stride.remove(id);
        String tag = tag(id);
        for (ServerLevel level : server.getAllLevels()) {
            List<Entity> old = new ArrayList<>();
            for (Entity e : level.getAllEntities()) {
                if (e.entityTags().contains(tag)) old.add(e);
            }
            old.forEach(Entity::discard);
        }
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player == null) return;
        ServerLevel level = player.level();
        run(level, "effect clear " + id + " minecraft:invisibility");
        run(level, "attribute " + id + " minecraft:scale base reset");
        run(level, "attribute " + id + " minecraft:fall_damage_multiplier base reset");
    }

    private static String tag(UUID id) {
        return "morph_" + id.toString().replace("-", "");
    }

    private static void message(ServerPlayer player, String text) {
        run(player.level(), "title " + player.getUUID() + " actionbar \"" + text + "\"");
    }

    private static void run(ServerLevel level, String command) {
        MinecraftServer server = level.getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withSuppressedOutput(),
                "execute in " + level.dimension().identifier() + " run " + command);
    }
}
