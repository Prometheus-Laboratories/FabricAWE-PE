package com.fastasyncworldedit.fabric;

import com.fastasyncworldedit.core.FaweCache;
import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.core.extent.processor.ProcessorScope;
import com.fastasyncworldedit.core.queue.IBatchProcessor;
import com.fastasyncworldedit.core.queue.IChunk;
import com.fastasyncworldedit.core.queue.IChunkGet;
import com.fastasyncworldedit.core.queue.IChunkSet;
import com.fastasyncworldedit.fabric.adapter.FabricNMS;
import com.github.quiltservertools.ledger.Ledger;
import com.github.quiltservertools.ledger.actionutils.ActionFactory;
import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.event.extent.EditSessionEvent;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.fabric.FabricWorld;
import com.sk89q.worldedit.fabric.FabricWorldEdit;
import com.sk89q.worldedit.internal.util.LogManagerCompat;
import com.sk89q.worldedit.util.eventbus.Subscribe;
import com.sk89q.worldedit.world.block.BlockTypesCache;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.apache.logging.log4j.Logger;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Logs every block a FAWE edit changes to Ledger, as source "worldedit" with the editing player, so
 * {@code /lg inspect} and {@code /lg rollback source:worldedit} cover WorldEdit edits.
 */
public final class LedgerLogger {

    private static final Logger LOGGER = LogManagerCompat.getLogger();
    private static final String SOURCE = "worldedit";

    @Subscribe
    public void onEditSession(EditSessionEvent event) {
        if (event.getStage() != EditSession.Stage.BEFORE_CHANGE || !(event.getWorld() instanceof FabricWorld world)) {
            return;
        }
        if (!(world.getWorld() instanceof ServerLevel level)) {
            return;
        }
        Actor actor = event.getActor();
        ServerPlayer player = null;
        if (actor != null && actor.isPlayer()) {
            MinecraftServer server = FabricWorldEdit.LIFECYCLED_SERVER.value().orElse(null);
            player = server == null ? null : server.getPlayerList().getPlayer(actor.getUniqueId());
        }
        String who = actor == null ? "unknown" : actor.getName();
        // a post-processor sees the final blocks (after region and limit trimming) with a copy of the old ones
        event.getExtent().addPostProcessor(new Processor(level, player, who));
    }

    private static final class Processor implements IBatchProcessor {

        private final ServerLevel level;
        private final ServerPlayer player;
        private final String who;
        private final AtomicLong logged = new AtomicLong();

        Processor(ServerLevel level, ServerPlayer player, String who) {
            this.level = level;
            this.player = player;
            this.who = who;
        }

        @Override
        public IChunkSet processSet(IChunk chunk, IChunkGet get, IChunkSet set) {
            return set;
        }

        @Override
        public void postProcess(IChunk chunk, IChunkGet get, IChunkSet set) {
            int limit = Settings.settings().HISTORY.LEDGER_MAX_CHANGES;
            int bx = chunk.getX() << 4;
            int bz = chunk.getZ() << 4;
            for (int layer = get.getMinSectionPosition(); layer <= get.getMaxSectionPosition(); layer++) {
                if (!set.hasSection(layer)) {
                    continue;
                }
                char[] from = get.load(layer);
                if (from == null) {
                    from = FaweCache.INSTANCE.EMPTY_CHAR_4096;
                }
                char[] to = Objects.requireNonNull(set.loadIfPresent(layer));
                int by = layer << 4;
                for (int index = 0; index < 4096; index++) {
                    char newOrdinal = to[index];
                    if (newOrdinal == BlockTypesCache.ReservedIDs.__RESERVED__) {
                        continue;
                    }
                    char oldOrdinal = from[index] == BlockTypesCache.ReservedIDs.__RESERVED__
                            ? BlockTypesCache.ReservedIDs.AIR : from[index];
                    if (oldOrdinal == newOrdinal) {
                        continue;
                    }
                    long count = logged.incrementAndGet();
                    if (limit >= 0 && count > limit) {
                        if (count == limit + 1L) {
                            LOGGER.warn("Edit by {} changed more than {} blocks; the rest is not logged to Ledger "
                                    + "(history.ledger-max-changes). It can still be undone with //undo.", who, limit);
                        }
                        return;
                    }
                    BlockPos pos = new BlockPos(bx + (index & 15), by + (index >> 8), bz + ((index >> 4) & 15));
                    Ledger.getApi().logAction(ActionFactory.INSTANCE.blockChangeAction(
                            (Level) level, pos, FabricNMS.ordinalToState(oldOrdinal), FabricNMS.ordinalToState(newOrdinal),
                            null, SOURCE, player
                    ));
                }
            }
        }

        @Override
        public Extent construct(Extent child) {
            // only queue-backed edits are logged; a per-block world edit has no chunk post-processing
            return child;
        }

        @Override
        public ProcessorScope getScope() {
            return ProcessorScope.READING_BLOCKS;
        }

    }

}
