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
        if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("ledger")) {
            com.sk89q.worldedit.WorldEdit.getInstance().getEventBus().register(new com.fastasyncworldedit.fabric.LedgerLogger());
            LOGGER.info("Logging FAWE edits to Ledger");
        }
    }

    /** Server started: build the block-state table off-thread so the first edit doesn't pay for it. */
    public static void onServerStarted() {
        prewarmTextures();
        CompletableFuture.runAsync(FabricNMS::ensureInit).exceptionally(e -> {
            LOGGER.warn("Could not prebuild the block state table; the first edit will build it", e);
            return null;
        });
    }

    /** Colour patterns (#darken, #color...) load every block texture on first use; do it off-thread when the asset jar is already downloaded. */
    private static void prewarmTextures() {
        java.io.File folder = new java.io.File(com.fastasyncworldedit.core.Fawe.platform().getDirectory(),
                com.fastasyncworldedit.core.configuration.Settings.settings().PATHS.TEXTURES);
        java.io.File[] jars = folder.listFiles((dir, name) -> name.endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            return; // shortcut: the first-ever use still downloads on the command thread, to avoid downloading for servers that never use it
        }
        CompletableFuture.runAsync(() -> com.fastasyncworldedit.core.Fawe.instance().getTextureUtil()).exceptionally(e -> {
            LOGGER.warn("Could not preload block textures; the first colour pattern will load them", e);
            return null;
        });
    }

}
