package com.fastasyncworldedit.fabric.adapter;

import com.sk89q.worldedit.internal.util.LogManagerCompat;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.CompletableFuture;

/** Startup entry points FabricWorldEdit calls into the adapter. */
public final class FabricAdapterHooks {

    private static final Logger LOGGER = LogManagerCompat.getLogger();

    private FabricAdapterHooks() {
    }

    /** Mod init: register the chunk ticket type (registries freeze afterwards) and the end-of-tick chunk sender. */
    public static void onInitialize() {
        FabricNMS.registerTicketType();
        ServerTickEvents.END_SERVER_TICK.register(FabricNMS::flushChunkSends);
    }

    /** Server started: build the block-state table off-thread so the first edit doesn't pay for it. */
    public static void onServerStarted() {
        CompletableFuture.runAsync(FabricNMS::ensureInit).exceptionally(e -> {
            LOGGER.warn("Could not prebuild the block state table; the first edit will build it", e);
            return null;
        });
    }

}
