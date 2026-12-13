package com.fastasyncworldedit.fabric.adapter;

import com.sk89q.worldedit.internal.util.LogManagerCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.Method;

/**
 * Hooks for optimisation mods that cache per-section or per-block state, which FAWE's section swaps bypass.
 * Reached by reflection so no mod is a dependency; a missing or changed API turns the hook off. Server thread only.
 */
final class ModCompat {

    private static final Logger LOGGER = LogManagerCompat.getLogger();

    // Lithium: LithiumSectionData#lithium$getSectionData -> SectionData#getChangeListener -> onChunkSectionInvalidated
    private static final Method SECTION_DATA;
    private static final Method CHANGE_LISTENER;
    private static final Method SECTION_INVALIDATED;
    // Lithium hoppers cache neighbouring inventories: UpdateReceiver#lithium$invalidateCacheOnNeighborUpdate(Direction)
    private static final Class<?> UPDATE_RECEIVER;
    private static final Method NEIGHBOR_UPDATE;

    static {
        Method sectionData = null;
        Method changeListener = null;
        Method invalidated = null;
        Class<?> receiver = null;
        Method neighborUpdate = null;
        try {
            sectionData = Class.forName("net.caffeinemc.mods.lithium.common.world.section.LithiumSectionData")
                    .getMethod("lithium$getSectionData");
            changeListener = Class.forName("net.caffeinemc.mods.lithium.common.world.section.LithiumSectionData$SectionData")
                    .getMethod("getChangeListener");
            invalidated = Class.forName("net.caffeinemc.mods.lithium.common.tracking.block.ChunkSectionChangeCallback")
                    .getMethod("onChunkSectionInvalidated", SectionPos.class);
        } catch (ClassNotFoundException absent) {
            sectionData = changeListener = invalidated = null;
        } catch (ReflectiveOperationException | LinkageError changed) {
            LOGGER.warn("Lithium section tracking API changed, FAWE won't invalidate its trackers: {}", changed.toString());
            sectionData = changeListener = invalidated = null;
        }
        try {
            receiver = Class.forName("net.caffeinemc.mods.lithium.common.hopper.UpdateReceiver");
            neighborUpdate = receiver.getMethod("lithium$invalidateCacheOnNeighborUpdate", Direction.class);
        } catch (ClassNotFoundException absent) {
            receiver = null;
        } catch (ReflectiveOperationException | LinkageError changed) {
            LOGGER.warn("Lithium hopper API changed, FAWE won't refresh hopper caches: {}", changed.toString());
            receiver = null;
        }
        SECTION_DATA = sectionData;
        CHANGE_LISTENER = changeListener;
        SECTION_INVALIDATED = invalidated;
        UPDATE_RECEIVER = receiver;
        NEIGHBOR_UPDATE = receiver == null ? null : neighborUpdate;
    }

    private ModCompat() {
    }

    /** A section object was swapped out: Lithium trackers listening to it must drop their caches, as on chunk unload. */
    static void sectionReplaced(LevelChunkSection previous, SectionPos pos) {
        if (SECTION_INVALIDATED == null) {
            return;
        }
        try {
            Object listener = CHANGE_LISTENER.invoke(SECTION_DATA.invoke(previous));
            if (listener != null) {
                SECTION_INVALIDATED.invoke(listener, pos);
            }
        } catch (ReflectiveOperationException e) {
            LOGGER.error("Could not invalidate Lithium trackers for section {}", pos, e);
        }
    }

    /** An inventory appeared or vanished at pos: neighbouring Lithium hoppers must re-scan, as Lithium's WorldEdit compat does. */
    static void blockEntityChanged(ServerLevel level, BlockPos pos) {
        if (NEIGHBOR_UPDATE == null) {
            return;
        }
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = pos.relative(direction);
            // getChunkNow never loads a chunk
            LevelChunk chunk = level.getChunkSource().getChunkNow(neighbor.getX() >> 4, neighbor.getZ() >> 4);
            BlockEntity blockEntity = chunk == null ? null : chunk.getBlockEntities().get(neighbor);
            if (UPDATE_RECEIVER.isInstance(blockEntity)) {
                try {
                    NEIGHBOR_UPDATE.invoke(blockEntity, direction.getOpposite());
                } catch (ReflectiveOperationException e) {
                    LOGGER.error("Could not refresh Lithium hopper cache at {}", neighbor, e);
                }
            }
        }
    }

}
