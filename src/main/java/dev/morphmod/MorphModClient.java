package dev.morphmod;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

public class MorphModClient implements ClientModInitializer {
    private boolean mode = false;

    @Override
    public void onInitializeClient() {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("morphmod", "main"));
        KeyMapping modeKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.morphmod.mode", InputConstants.Type.KEYSYM, InputConstants.KEY_N, category));
        KeyMapping morphKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.morphmod.morph", InputConstants.Type.KEYSYM, InputConstants.KEY_R, category));

        KeyMapping swarmKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.morphmod.swarm", InputConstants.Type.KEYSYM, InputConstants.KEY_G, category));
        KeyMapping warpKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.morphmod.warp", InputConstants.Type.KEYSYM, InputConstants.KEY_V, category));

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> mode = false);

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            while (modeKey.consumeClick()) {
                mode = !mode;
                ClientPlayNetworking.send(new ActionPayload(mode ? 1 : 0));
            }
            while (morphKey.consumeClick()) {
                if (mode) ClientPlayNetworking.send(new ActionPayload(2));
            }
            while (swarmKey.consumeClick()) {
                if (mode) ClientPlayNetworking.send(new ActionPayload(3));
            }
            while (warpKey.consumeClick()) {
                if (mode) ClientPlayNetworking.send(new ActionPayload(4));
            }
            // walking into bars, fences or doors: ask the server to squeeze through
            if (mode && client.player.isInvisible() && client.player.horizontalCollision
                    && client.options.keyUp.isDown() && client.player.tickCount % 5 == 0) {
                ClientPlayNetworking.send(new ActionPayload(5));
            }
            // climb walls while morphed
            if (mode && client.player.isInvisible() && client.player.horizontalCollision) {
                Vec3 v = client.player.getDeltaMovement();
                client.player.setDeltaMovement(v.x, 0.2, v.z);
            }
        });
    }
}
