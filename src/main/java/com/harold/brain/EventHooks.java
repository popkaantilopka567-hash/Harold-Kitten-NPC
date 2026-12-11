package com.harold.brain;

import com.harold.entity.HaroldEntity;
import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;

/** Подписки на события игры. Вся логика — в WorldWatcher / ChatBrain / HaroldManager. */
public final class EventHooks {
    private EventHooks() {}

    public static void register() {
        ServerTickEvents.END_SERVER_TICK.register(HaroldManager::tick);
        ServerLifecycleEvents.SERVER_STARTED.register(s -> HaroldManager.clear());
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> HaroldManager.clear());

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> HaroldManager.onJoin(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> HaroldManager.onDisconnect(handler.getPlayer()));

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer p) {
                WorldWatcher.onPlayerDeath(p, source);
                return;
            }
            if (entity instanceof HaroldEntity) return;
            if (source.getEntity() instanceof ServerPlayer killer) {
                WorldWatcher.onKill(killer, entity);
            } else if (source.getEntity() instanceof HaroldEntity h) {
                WorldWatcher.onHaroldKill(h, entity);
            }
        });

        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (source.is(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION) && !(entity instanceof HaroldEntity)) {
                WorldWatcher.onExplosionNear(entity);
            }
            if (entity instanceof HaroldEntity hh && source.is(net.minecraft.tags.DamageTypeTags.IS_FIRE)) {
                HaroldMemory.Profile hp = hh.brain.profile();
                if (hp != null && hp.has(Skills.FIREPROOF)) {
                    hh.clearFire();
                    return false;
                }
            }
            if (entity instanceof ServerPlayer p && amount > 0) {
                // Мягкие лапы: рядом с Гарольдом небольшие падения не больно
                if (source.is(net.minecraft.tags.DamageTypeTags.IS_FALL) && amount <= 6 && HaroldManager.softPaws(p)) return false;
                WorldWatcher.onPlayerDamaged(p, source, amount);
            }
            return true;
        });

        // Ангел-хранитель: раз в день принимает смертельный удар на себя
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayer p && HaroldManager.tryAngelSave(p)) {
                p.setHealth(6.0f);
                return false;
            }
            return true;
        });

        // монстры охотятся на Гарольда, а криперы его боятся (как кошек)
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> MobTweaks.onMobLoad(entity));

        EntitySleepEvents.ALLOW_SLEEPING.register((player, pos) ->
                player instanceof ServerPlayer sp ? WorldWatcher.allowSleep(sp, pos) : null);

        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (!alive) WorldWatcher.onPlayerRespawn(newPlayer);
        });

        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (player instanceof ServerPlayer sp) WorldWatcher.onBlockBreak(sp, state);
        });

        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (!level.isClientSide && player instanceof ServerPlayer sp && !sp.isSpectator()) {
                WorldWatcher.onUseBlock(sp, level.getBlockState(hit.getBlockPos()), player.getItemInHand(hand));
            }
            return InteractionResult.PASS;
        });

        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (!level.isClientSide && hand == net.minecraft.world.InteractionHand.MAIN_HAND && player instanceof ServerPlayer sp) {
                WorldWatcher.onUseEntity(sp, entity, player.getItemInHand(hand));
            }
            return InteractionResult.PASS;
        });

        UseItemCallback.EVENT.register((player, level, hand) -> {
            if (!level.isClientSide && player instanceof ServerPlayer sp) {
                WorldWatcher.onUseItem(sp, player.getItemInHand(hand));
            }
            return net.minecraft.world.InteractionResultHolder.pass(player.getItemInHand(hand));
        });

        EntitySleepEvents.START_SLEEPING.register((entity, pos) -> {
            if (entity instanceof ServerPlayer p) WorldWatcher.onSleep(p, pos);
        });
        EntitySleepEvents.STOP_SLEEPING.register((entity, pos) -> {
            if (entity instanceof ServerPlayer p) WorldWatcher.onWake(p);
        });

        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) ->
                WorldWatcher.onPlayerChangedWorld(player));

        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) ->
                ChatBrain.onChat(sender, message.signedContent()));
    }

    static boolean isHarold(LivingEntity e) {
        return e instanceof HaroldEntity;
    }
}
