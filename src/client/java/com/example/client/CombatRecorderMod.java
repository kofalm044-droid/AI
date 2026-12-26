package com.example.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class CombatRecorderMod implements ClientModInitializer {
    private static KeyMapping recordKey;
    private static boolean wasDown;
    private static boolean recording;
    private static long tickCounter;
    private static float prevYaw;
    private static float prevPitch;
    private static boolean hasPrevRot;
    private static int prevSwingTime;
    private static BufferedWriter writer;
    private static Path currentLogPath;

    @Override
    public void onInitializeClient() {
        recordKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.silenthud.record_combat",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_F8,
                KeyMapping.Category.MISC
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (recordKey != null) {
                boolean down = recordKey.isDown();
                if (down && !wasDown) {
                    toggleRecording(client);
                }
                wasDown = down;
                while (recordKey.consumeClick()) {
                    // drain queue
                }
            }

            if (!recording || client.player == null || client.level == null) {
                return;
            }

            recordTick(client, client.player);
        });
    }

    private static void toggleRecording(Minecraft client) {
        if (!recording) {
            try {
                Path dir = FabricLoader.getInstance().getConfigDir();
                Files.createDirectories(dir);
                String stamp = Instant.now().toString().replace(":", "-");
                currentLogPath = dir.resolve("combat_log_" + stamp + ".jsonl");
                writer = Files.newBufferedWriter(currentLogPath, StandardCharsets.UTF_8);
                recording = true;
                tickCounter = 0;
                hasPrevRot = false;
                prevSwingTime = 0;
                if (client.player != null) {
                    client.player.displayClientMessage(
                            Component.literal("Запись боя ON: " + currentLogPath.getFileName()), true);
                }
            } catch (IOException e) {
                recording = false;
                if (client.player != null) {
                    client.player.displayClientMessage(
                            Component.literal("Ошибка старта записи: " + e.getMessage()), true);
                }
            }
        } else {
            stopRecording(client);
        }
    }

    private static void stopRecording(Minecraft client) {
        recording = false;
        if (writer != null) {
            try {
                writer.flush();
                writer.close();
            } catch (IOException ignored) {
            }
            writer = null;
        }
        if (client.player != null) {
            String name = currentLogPath != null ? currentLogPath.getFileName().toString() : "log";
            client.player.displayClientMessage(Component.literal("Запись боя OFF (" + name + ")"), true);
        }
    }

    private static void recordTick(Minecraft client, Player player) {
        if (writer == null) return;

        float yaw = player.getYRot();
        float pitch = player.getXRot();
        float dYaw = hasPrevRot ? Mth.wrapDegrees(yaw - prevYaw) : 0.0F;
        float dPitch = hasPrevRot ? (pitch - prevPitch) : 0.0F;
        prevYaw = yaw;
        prevPitch = pitch;
        hasPrevRot = true;

        boolean attackStarted = player.swingTime > 0 && prevSwingTime == 0;
        prevSwingTime = player.swingTime;

        String hitType = "NONE";
        double targetDist = -1.0;
        boolean targetLiving = false;
        if (client.hitResult != null) {
            hitType = client.hitResult.getType().name();
            if (client.hitResult.getType() == HitResult.Type.ENTITY
                    && client.hitResult instanceof EntityHitResult ehr) {
                Entity e = ehr.getEntity();
                targetDist = Math.sqrt(player.distanceToSqr(e));
                targetLiving = e instanceof LivingEntity;
            }
        }

        List<String> keys = new ArrayList<>();
        if (client.options != null) {
            addIfDown(keys, "W", client.options.keyUp);
            addIfDown(keys, "S", client.options.keyDown);
            addIfDown(keys, "A", client.options.keyLeft);
            addIfDown(keys, "D", client.options.keyRight);
            addIfDown(keys, "JUMP", client.options.keyJump);
            addIfDown(keys, "SPRINT", client.options.keySprint);
            addIfDown(keys, "ATTACK", client.options.keyAttack);
            addIfDown(keys, "USE", client.options.keyUse);
        }

        String itemId = player.getMainHandItem().isEmpty()
                ? "air"
                : player.getMainHandItem().getItem().toString().toLowerCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"t\":").append(tickCounter++)
                .append(",\"yaw\":").append(fmt(yaw))
                .append(",\"pitch\":").append(fmt(pitch))
                .append(",\"dyaw\":").append(fmt(dYaw))
                .append(",\"dpitch\":").append(fmt(dPitch))
                .append(",\"vy\":").append(fmt(player.getDeltaMovement().y))
                .append(",\"ground\":").append(player.onGround())
                .append(",\"fall\":").append(fmt(player.fallDistance))
                .append(",\"sprint\":").append(player.isSprinting())
                .append(",\"strength\":").append(fmt(player.getAttackStrengthScale(1.0F)))
                .append(",\"swing\":").append(attackStarted)
                .append(",\"hit\":\"").append(hitType).append('"')
                .append(",\"living\":").append(targetLiving)
                .append(",\"dist\":").append(targetDist < 0 ? -1 : fmt(targetDist))
                .append(",\"item\":\"").append(escape(itemId)).append('"')
                .append(",\"keys\":[").append(joinJsonStrings(keys)).append(']')
                .append("}\n");

        try {
            writer.write(sb.toString());
            if (tickCounter % 40 == 0) {
                writer.flush();
            }
        } catch (IOException ignored) {
            stopRecording(client);
        }
    }

    private static void addIfDown(List<String> out, String label, KeyMapping mapping) {
        if (mapping != null && mapping.isDown()) {
            out.add(label);
        }
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String joinJsonStrings(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(escape(list.get(i))).append('"');
        }
        return sb.toString();
    }
}
