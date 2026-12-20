package com.fastasyncworldedit.fabric.adapter;

import net.minecraft.server.MinecraftServer;
import java.util.Iterator;
import java.util.Set;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.server.level.TicketType;
import net.minecraft.core.registries.BuiltInRegistries;
import com.fastasyncworldedit.core.queue.IChunkSet;
import java.util.function.Supplier;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.core.SectionPos;
import net.minecraft.core.BlockPos;
import java.util.BitSet;
import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.FaweCache;
import com.fastasyncworldedit.core.math.BitArrayUnstretched;
import com.fastasyncworldedit.core.math.IntPair;
import com.fastasyncworldedit.core.nbt.FaweCompoundTag;
import com.fastasyncworldedit.core.util.MathMan;
import com.fastasyncworldedit.core.util.ReflectionUtils;
import com.fastasyncworldedit.core.util.TaskManager;
import com.sk89q.worldedit.fabric.FabricAdapter;
import com.sk89q.worldedit.fabric.internal.NBTConverter;
import com.sk89q.worldedit.internal.util.LogManagerCompat;
import com.sk89q.worldedit.world.biome.BiomeType;
import com.sk89q.worldedit.world.biome.BiomeTypes;
import com.sk89q.worldedit.world.block.BlockTypesCache;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.ThreadingDetector;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import org.apache.logging.log4j.Logger;
import org.enginehub.linbus.tree.LinCompoundTag;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.StampedLock;
import java.util.function.IntFunction;
import java.util.stream.LongStream;

/**
 * Minecraft-version-specific helpers for {@link FabricGetBlocks}. Ported from FAWE's PaperweightPlatformAdapter and NMSAdapter
 * (Spigot code paths), using the access widener instead of reflection.
 */
public final class FabricNMS {

    private static final Logger LOGGER = LogManagerCompat.getLogger();

    private FabricNMS() {
    }

    // ---- Block state <-> FAWE ordinal mapping ----

    private static volatile boolean initialised;
    private static int[] ibdToOrdinal;
    private static int[] ordinalToIbdID;
    private static BlockState[] ordinalToState;

    static void ensureInit() {
        if (initialised) {
            return;
        }
        synchronized (FabricNMS.class) {
            if (initialised) {
                return;
            }
            int[] toOrdinal = new int[Block.BLOCK_STATE_REGISTRY.size()];
            int[] toId = new int[BlockTypesCache.states.length];
            BlockState[] toState = new BlockState[BlockTypesCache.states.length];
            BlockState air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            Arrays.fill(toState, air);
            Arrays.fill(toId, Block.BLOCK_STATE_REGISTRY.getId(air));
            for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
                int id = Block.BLOCK_STATE_REGISTRY.getId(state);
                com.sk89q.worldedit.world.block.BlockState weState = FabricAdapter.adapt(state);
                char ordinal = weState.getOrdinalChar();
                // a state only reads its block entity (chest items, sign text) once its material is resolved; Paper FAWE does this too
                weState.getMaterial();
                toOrdinal[id] = ordinal;
                toId[ordinal] = id;
                toState[ordinal] = state;
            }
            ibdToOrdinal = toOrdinal;
            ordinalToIbdID = toId;
            ordinalToState = toState;
            initialised = true;
        }
    }

    public static char adaptToChar(BlockState state) {
        ensureInit();
        int id = Block.BLOCK_STATE_REGISTRY.getId(state);
        if (id < 0 || id >= ibdToOrdinal.length) {
            return BlockTypesCache.ReservedIDs.AIR;
        }
        return (char) ibdToOrdinal[id];
    }

    public static BlockState ordinalToState(int ordinal) {
        ensureInit();
        return ordinalToState[ordinal];
    }

    public static void mapFromGlobalPalette(char[] data) {
        ensureInit();
        for (int i = 0; i < 4096; i++) {
            data[i] = (char) ibdToOrdinal[data[i]];
        }
    }

    public static void mapWithPalette(char[] data, char[] paletteToOrdinal) {
        for (int i = 0; i < 4096; i++) {
            data[i] = paletteToOrdinal[data[i]];
        }
    }

    // ---- Palette creation (NMSAdapter) ----

    static int createPalette(
            int[] blockToPalette, int[] paletteToBlock, int[] blocksCopy, char[] set
    ) {
        int numPaletteEntries = 0;
        for (int i = 0; i < 4096; i++) {
            int ordinal = Math.max(set[i], BlockTypesCache.ReservedIDs.AIR);
            if (blockToPalette[ordinal] == Integer.MAX_VALUE) {
                blockToPalette[ordinal] = numPaletteEntries;
                paletteToBlock[numPaletteEntries] = ordinal;
                numPaletteEntries++;
            }
        }
        mapPalette(blockToPalette, blocksCopy, set);
        return numPaletteEntries;
    }

    static int createPalette(
            int layer, int[] blockToPalette, int[] paletteToBlock, int[] blocksCopy, IntFunction<char[]> get, char[] set
    ) {
        int numPaletteEntries = 0;
        char[] getArr = null;
        for (int i = 0; i < 4096; i++) {
            char ordinal = set[i];
            if (ordinal == BlockTypesCache.ReservedIDs.__RESERVED__) {
                if (getArr == null) {
                    getArr = get.apply(layer);
                }
                ordinal = getArr[i];
                // written back so the cached GET chunk is updated with the real block
                set[i] = (char) Math.max(ordinal, BlockTypesCache.ReservedIDs.AIR);
            }
            if (blockToPalette[ordinal] == Integer.MAX_VALUE) {
                blockToPalette[ordinal] = numPaletteEntries;
                paletteToBlock[numPaletteEntries] = ordinal;
                numPaletteEntries++;
            }
        }
        mapPalette(blockToPalette, blocksCopy, set);
        return numPaletteEntries;
    }

    private static void mapPalette(int[] blockToPalette, int[] blocksCopy, char[] set) {
        int oldVal = blockToPalette[BlockTypesCache.ReservedIDs.__RESERVED__];
        blockToPalette[BlockTypesCache.ReservedIDs.__RESERVED__] = blockToPalette[BlockTypesCache.ReservedIDs.AIR];
        for (int i = 0; i < 4096; i++) {
            blocksCopy[i] = blockToPalette[set[i]];
        }
        blockToPalette[BlockTypesCache.ReservedIDs.__RESERVED__] = oldVal;
    }

    static LevelChunkSection newChunkSection(
            int layer,
            @Nullable IntFunction<char[]> get,
            char[] set,
            ServerLevel level,
            @Nullable PalettedContainer<Holder<Biome>> biomes
    ) {
        final int[] blockToPalette = FaweCache.INSTANCE.BLOCK_TO_PALETTE.get();
        final int[] paletteToBlock = FaweCache.INSTANCE.PALETTE_TO_BLOCK.get();
        final long[] blockStates = FaweCache.INSTANCE.BLOCK_STATES.get();
        final int[] blocksCopy = FaweCache.INSTANCE.SECTION_BLOCKS.get();
        try {
            int numPalette = get == null
                    ? createPalette(blockToPalette, paletteToBlock, blocksCopy, set)
                    : createPalette(layer, blockToPalette, paletteToBlock, blocksCopy, get, set);

            LongStream bits = null;
            if (numPalette != 1) {
                int bitsPerEntry = Math.max(4, Mth.ceillog2(numPalette));
                final int blockBitArrayEnd = MathMan.longArrayLength(bitsPerEntry, 4096);
                new BitArrayUnstretched(bitsPerEntry, 4096, blockStates).fromRaw(blocksCopy);
                bits = Arrays.stream(blockStates, 0, blockBitArrayEnd);
            }
            List<BlockState> palette = new ArrayList<>(numPalette);
            for (int i = 0; i < numPalette; i++) {
                palette.add(ordinalToState(paletteToBlock[i]));
            }
            var packed = new PalettedContainerRO.PackedData<>(palette, Optional.ofNullable(bits));
            PalettedContainer<BlockState> states = PalettedContainer.unpack(level.palettedContainerFactory().blockStatesStrategy(), packed).getOrThrow();
            if (biomes == null) {
                biomes = newBiomes(level);
            }
            return new LevelChunkSection(states, biomes);
        } finally {
            Arrays.fill(blockToPalette, Integer.MAX_VALUE);
            Arrays.fill(paletteToBlock, Integer.MAX_VALUE);
            Arrays.fill(blockStates, 0);
            Arrays.fill(blocksCopy, 0);
        }
    }

    // ---- Version-specific accessors (the only Minecraft API differences between branches live here) ----

    static int minY(ServerLevel level) {
        return level.getMinY();
    }

    static int maxY(ServerLevel level) {
        return level.getMaxY();
    }

    static Registry<Biome> biomeRegistry(ServerLevel level) {
        return level.registryAccess().lookupOrThrow(Registries.BIOME);
    }

    static Holder<Biome> biomeAt(LevelChunkSection section, int x, int y, int z) {
        return section.getBiome(x, y, z);
    }

    static PalettedContainer<Holder<Biome>> newBiomes(ServerLevel level) {
        return level.palettedContainerFactory().createForBiomes();
    }

    static void markUnsaved(LevelChunk chunk) {
        chunk.markUnsaved();
    }

    @Nullable
    static EntityType<?> entityType(ServerLevel level, String id) {
        return level.registryAccess().lookupOrThrow(Registries.ENTITY_TYPE).getOptional(Identifier.parse(id)).orElse(null);
    }

    @Nullable
    static Entity createEntity(EntityType<?> type, ServerLevel level) {
        return type.create(level, EntitySpawnReason.COMMAND);
    }

    static void loadEntity(Entity entity, LinCompoundTag tag, double x, double y, double z, float yaw, float pitch) {
        entity.load(createInput(entity.level().registryAccess(), tag));
        entity.absSnapTo(x, y, z, yaw, pitch);
    }

    static void loadBlockEntity(net.minecraft.world.level.block.entity.BlockEntity blockEntity, LinCompoundTag tag) {
        blockEntity.loadWithComponents(createInput(blockEntity.getLevel().registryAccess(), tag));
    }

    // ---- Biomes ----

    static int biomeId(Registry<Biome> registry, BiomeType type) {
        return registry.getId(registry.getValue(Identifier.parse(type.id())));
    }

    static BiomeType adapt(Holder<Biome> biome) {
        return biome.unwrapKey()
                .map(key -> BiomeTypes.get(key.identifier().toString()))
                .orElse(BiomeTypes.OCEAN);
    }

    /**
     * Create a new biome container. Only used when no section existed beforehand.
     */
    static PalettedContainer<Holder<Biome>> getBiomePalettedContainer(
            BiomeType[] biomes, Registry<Biome> registry, IdMap<Holder<Biome>> idMap
    ) {
        if (biomes == null) {
            return null;
        }
        List<Holder<Biome>> palette = new ArrayList<>();
        for (BiomeType type : new LinkedHashSet<>(Arrays.asList(biomes))) {
            palette.add(idMap.byIdOrThrow(biomeId(registry, type == null ? BiomeTypes.PLAINS : type)));
        }
        int bitsPerEntry = MathMan.log2nlz(palette.size() - 1);
        if (bitsPerEntry > 3) {
            bitsPerEntry = MathMan.log2nlz(idMap.size() - 1);
        }
        int arrayLength = MathMan.longArrayLength(Math.max(bitsPerEntry, 1), 64);
        var packed = new PalettedContainerRO.PackedData<>(palette, Optional.of(LongStream.of(new long[arrayLength])), bitsPerEntry);
        PalettedContainer<Holder<Biome>> container = PalettedContainer.unpack(Strategy.createForBiomes(idMap), packed).getOrThrow();
        int index = 0;
        for (int y = 0; y < 4; y++) {
            for (int z = 0; z < 4; z++) {
                for (int x = 0; x < 4; x++, index++) {
                    BiomeType type = biomes[index];
                    if (type != null) {
                        container.set(x, y, z, idMap.byIdOrThrow(biomeId(registry, type)));
                    }
                }
            }
        }
        return container;
    }

    static void setBiomesToChunkSection(LevelChunkSection section, PalettedContainer<Holder<Biome>> biomes) {
        section.biomes = biomes;
    }

    @SuppressWarnings("unchecked")
    static <T> T paletteGet(PalettedContainer<T> container, int index) {
        return container.get(index);
    }

    // ---- Section locking ----

    static void clearCounts(LevelChunkSection section) {
        section.tickingFluidCount = 0;
        section.tickingBlockCount = 0;
    }

    // Same as upstream FAWE on Paper: with no ThreadingDetector there is nothing to wrap, so hand out a private lock.
    private static final ThreadLocal<DelegateSemaphore> NO_DETECTOR_LOCK =
            ThreadLocal.withInitial(() -> new DelegateSemaphore(1, null));

    static DelegateSemaphore applyLock(LevelChunkSection section) {
        synchronized (section) {
            ThreadingDetector detector = section.getStates().threadingDetector;
            // Lithium/C2ME and similar mods remove PalettedContainer's ThreadingDetector
            if (detector == null) {
                return NO_DETECTOR_LOCK.get();
            }
            synchronized (detector) {
                Semaphore current = detector.lock;
                if (current instanceof DelegateSemaphore delegate) {
                    return delegate;
                }
                DelegateSemaphore newLock = new DelegateSemaphore(1, current);
                detector.lock = newLock;
                return newLock;
            }
        }
    }

    /**
     * Section swaps bypass LevelChunk#setBlockState, so do what it would have: light checks, create or drop block entities
     * to match the new states (also catching any placed during the edit), refresh Lithium hoppers. Server thread only.
     */
    // shortcut: one light check per set block, like vanilla /fill; very large edits queue a lot of light work, batch per section if that hurts.
    /**
     * Whether {@link #afterWrite} must visit a changed block. Like vanilla setBlock, light is only rechecked when
     * the block's light properties change; per-block light checks are the server-thread cost of big edits.
     */
    static boolean needsAfterWrite(BlockState old, BlockState now) {
        return old.hasBlockEntity() || now.hasBlockEntity() || LightEngine.hasDifferentLightProperties(old, now);
    }

    static void afterWrite(ServerLevel level, LevelChunk chunk, int chunkX, int chunkZ, int minLayer, BitSet[] changed) {
        LevelLightEngine engine = level.getChunkSource().getLightEngine();
        LevelChunkSection[] sections = chunk.getSections();
        int count = 0;
        for (BitSet bits : changed) {
            count += bits == null ? 0 : bits.cardinality();
        }
        // many changed blocks: one whole-chunk relight is far cheaper than a light check per block
        boolean relit = count >= RELIGHT_THRESHOLD && relightChunk(level, chunkX, chunkZ);
        for (int i = 0; i < changed.length; i++) {
            if (changed[i] == null || sections[i] == null) {
                continue;
            }
            int layer = minLayer + i;
            engine.updateSectionStatus(SectionPos.of(chunkX, layer, chunkZ), sections[i].hasOnlyAir());
            for (int idx = changed[i].nextSetBit(0); idx >= 0; idx = changed[i].nextSetBit(idx + 1)) {
                BlockPos pos = new BlockPos((chunkX << 4) | (idx & 15), (layer << 4) | (idx >> 8), (chunkZ << 4) | ((idx >> 4) & 15));
                if (!relit) {
                    engine.checkBlock(pos);
                }
                BlockState state = sections[i].getBlockState(idx & 15, idx >> 8, (idx >> 4) & 15);
                BlockEntity blockEntity = chunk.getBlockEntities().get(pos);
                if (blockEntity != null && !blockEntity.getType().isValid(state)) {
                    chunk.removeBlockEntity(pos);
                    ModCompat.blockEntityChanged(level, pos);
                } else if (blockEntity == null && state.hasBlockEntity()
                        && chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE) != null) {
                    ModCompat.blockEntityChanged(level, pos);
                }
            }
        }
    }

    private static final int RELIGHT_THRESHOLD = 4096;
    // ScalableLux (Starlight) API, looked up by reflection: it is an optional mod
    private static final Class<?> STARLIGHT_PROVIDER;
    private static final java.lang.reflect.Method STARLIGHT_ENGINE;
    private static final java.lang.reflect.Method STARLIGHT_SCHEDULE;
    private static final java.lang.reflect.Method STARLIGHT_RELIGHT;

    static {
        Class<?> provider = null;
        java.lang.reflect.Method engine = null;
        java.lang.reflect.Method schedule = null;
        java.lang.reflect.Method relight = null;
        try {
            provider = Class.forName("ca.spottedleaf.starlight.common.light.StarLightLightingProvider");
            Class<?> iface = Class.forName("ca.spottedleaf.starlight.common.light.StarLightInterface");
            engine = provider.getMethod("getLightEngine");
            schedule = iface.getMethod("scheduleChunkLight", ChunkPos.class, Runnable.class);
            relight = iface.getMethod("relightChunks", Set.class, java.util.function.Consumer.class, java.util.function.IntConsumer.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            provider = null;
        }
        STARLIGHT_PROVIDER = provider;
        STARLIGHT_ENGINE = engine;
        STARLIGHT_SCHEDULE = schedule;
        STARLIGHT_RELIGHT = relight;
    }

    /**
     * Queue a full relight of the chunk as a ScalableLux light task, so it runs under ScalableLux's own area lock, then
     * resend the chunk. False when ScalableLux is not the light engine: the caller checks each block instead.
     */
    static boolean relightChunk(ServerLevel level, int chunkX, int chunkZ) {
        LevelLightEngine engine = level.getChunkSource().getLightEngine();
        if (STARLIGHT_PROVIDER == null || !STARLIGHT_PROVIDER.isInstance(engine)) {
            return false;
        }
        try {
            Object starlight = STARLIGHT_ENGINE.invoke(engine);
            ChunkPos pos = new ChunkPos(chunkX, chunkZ);
            IntPair pair = new IntPair(chunkX, chunkZ);
            java.util.function.Consumer<ChunkPos> resend = relit -> sendChunk(pair, level, chunkX, chunkZ);
            java.util.function.IntConsumer done = n -> { };
            Runnable task = () -> {
                try {
                    STARLIGHT_RELIGHT.invoke(starlight, Set.of(pos), resend, done);
                } catch (ReflectiveOperationException e) {
                    LOGGER.error("Failed to relight chunk {}, {}", chunkX, chunkZ, e);
                }
            };
            STARLIGHT_SCHEDULE.invoke(starlight, pos, task);
            level.getChunkSource().getLightEngine().tryScheduleUpdate();
            return true;
        } catch (ReflectiveOperationException e) {
            LOGGER.error("ScalableLux relight unavailable, checking light per block", e);
            return false;
        }
    }

    // ---- Chunk loading / sending ----

    /** Run on the server thread and wait: server.submit runs between ticks, unlike TaskManager.sync's per-tick budget. */
    static <T> T onServerThread(ServerLevel level, Supplier<T> task) {
        return Fawe.isMainThread() ? task.get() : level.getServer().submit(task).join();
    }

    /** Whether any block entity of the chunk sits on a block the edit changes. Off-thread, so a race reads as "yes". */
    static boolean mayTouchBlockEntity(LevelChunk chunk, IChunkSet set) {
        List<BlockPos> positions;
        try {
            positions = List.copyOf(chunk.getBlockEntities().keySet());
        } catch (RuntimeException concurrentlyModified) {
            return true;
        }
        for (BlockPos pos : positions) {
            if (set.hasSection(pos.getY() >> 4)
                    && set.getBlock(pos.getX() & 15, pos.getY(), pos.getZ() & 15).getOrdinal() != BlockTypesCache.ReservedIDs.__RESERVED__) {
                return true;
            }
        }
        return false;
    }


    // Keeps chunks FAWE loads or edits loaded for 15 s after their last use, like Paper FAWE's UNLOAD_COOLDOWN ticket.
    private static TicketType editTicket;
    // Holds a written chunk loaded until its server-thread finish (save mark, light, send) has run, which can lag the
    // write by longer than editTicket lasts; released by releaseWriteHold, the timeout only covers a failed finish.
    private static TicketType writeHoldTicket;

    /** Mod init only: the ticket registry freezes afterwards. */
    static void registerTicketType() {
        editTicket = Registry.register(BuiltInRegistries.TICKET_TYPE, "worldedit:edit", new TicketType(300L, TicketType.FLAG_LOADING));
        writeHoldTicket = Registry.register(BuiltInRegistries.TICKET_TYPE, "worldedit:edit_hold", new TicketType(12000L, TicketType.FLAG_LOADING));
    }

    private static void addWriteHold(ServerLevel level, int chunkX, int chunkZ) {
        level.getChunkSource().addTicketWithRadius(writeHoldTicket, new ChunkPos(chunkX, chunkZ), 0);
    }

    /** Server thread only. */
    static void releaseWriteHold(ServerLevel level, int chunkX, int chunkZ) {
        addEditTicket(level, chunkX, chunkZ); // 15 s more, for the chunk packet sent right after
        level.getChunkSource().removeTicketWithRadius(writeHoldTicket, new ChunkPos(chunkX, chunkZ), 0);
    }

    private static void addEditTicket(ServerLevel level, int chunkX, int chunkZ) {
        level.getChunkSource().addTicketWithRadius(editTicket, new ChunkPos(chunkX, chunkZ), 0);
    }

    /**
     * The chunk an edit reads and writes, loaded and holding a fresh edit ticket. A chunk loaded earlier (the preload)
     * can lose its 15 s ticket during a long edit and unload, and writes into it are lost; taking the ticket and the
     * chunk in one server-thread task means it cannot unload in between.
     */
    static CompletableFuture<LevelChunk> loadForEdit(ServerLevel level, int chunkX, int chunkZ, boolean write) {
        Supplier<LevelChunk> ticketAndGet = () -> {
            addEditTicket(level, chunkX, chunkZ);
            if (write) {
                addWriteHold(level, chunkX, chunkZ);
            }
            return level.getChunkSource().getChunkNow(chunkX, chunkZ);
        };
        if (Fawe.isMainThread()) {
            LevelChunk chunk = ticketAndGet.get();
            return CompletableFuture.completedFuture(chunk != null ? chunk : level.getChunk(chunkX, chunkZ));
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            LevelChunk chunk = onServerThread(level, ticketAndGet);
            if (chunk != null) {
                return CompletableFuture.completedFuture(chunk);
            }
            ensureLoaded(level, chunkX, chunkZ).exceptionally(failure -> null).join();
        }
        // the parallel load kept failing: load it the blocking way rather than skip the chunk
        return CompletableFuture.completedFuture(onServerThread(level, () -> {
            LevelChunk chunk = level.getChunk(chunkX, chunkZ);
            ticketAndGet.get();
            return chunk;
        }));
    }

    public static CompletableFuture<LevelChunk> ensureLoaded(ServerLevel level, int chunkX, int chunkZ) {
        // getChunkNow returns null off the server thread, so read the holder's full-chunk future instead
        ChunkHolder holder = level.getChunkSource().chunkMap.getVisibleChunkIfPresent(ChunkPos.pack(chunkX, chunkZ));
        if (holder != null) {
            var result = holder.getFullChunkFuture().getNow(null);
            LevelChunk chunk = result == null ? null : result.orElse(null);
            if (chunk != null) {
                // keep it loaded while FAWE works on it
                level.getServer().execute(() -> addEditTicket(level, chunkX, chunkZ));
                return CompletableFuture.completedFuture(chunk);
            }
        }
        if (Fawe.isMainThread()) {
            addEditTicket(level, chunkX, chunkZ);
            return CompletableFuture.completedFuture(level.getChunk(chunkX, chunkZ));
        }
        // Off the server thread vanilla getChunkFuture doesn't block; on it, it would wait for the load (one chunk at a time).
        level.getServer().execute(() -> addEditTicket(level, chunkX, chunkZ));
        return level.getChunkSource().getChunkFuture(chunkX, chunkZ, ChunkStatus.FULL, true).thenApply(result -> {
            LevelChunk chunk = result == null ? null : (LevelChunk) result.orElse(null);
            if (chunk == null) {
                throw new IllegalStateException("Could not load chunk " + chunkX + "," + chunkZ);
            }
            return chunk;
        });
    }

    private static final Map<ServerLevel, ConcurrentHashMap<IntPair, ChunkSendLock>> SENDING_CHUNKS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static ConcurrentHashMap<IntPair, ChunkSendLock> sendingChunks(ServerLevel level) {
        return SENDING_CHUNKS.computeIfAbsent(level, k -> new ConcurrentHashMap<>());
    }

    static final class StampLockHolder {
        long stamp;
        ChunkSendLock chunkLock;
    }

    static final class ChunkSendLock {
        final StampedLock lock = new StampedLock();
        boolean writeWaiting;
    }

    /**
     * Atomically swap a chunk section, waiting for any in-flight chunk packet build of this chunk to finish first.
     */
    static boolean setSectionAtomic(
            ServerLevel level, IntPair pair, LevelChunkSection[] sections, LevelChunkSection expected,
            LevelChunkSection value, int layer
    ) {
        if (layer < 0 || layer >= sections.length) {
            return false;
        }
        if (Fawe.isMainThread()) {
            return swapSection(level, pair, sections, expected, value, layer);
        }
        StampLockHolder holder = new StampLockHolder();
        ConcurrentHashMap<IntPair, ChunkSendLock> chunks = sendingChunks(level);
        chunks.compute(pair, (k, lock) -> {
            if (lock == null) {
                lock = new ChunkSendLock();
            } else if (lock.writeWaiting) {
                throw new IllegalStateException("Attempting to write chunk section when write is already ongoing?!");
            }
            holder.stamp = lock.lock.tryWriteLock();
            holder.chunkLock = lock;
            lock.writeWaiting = true;
            return lock;
        });
        try {
            if (holder.stamp == 0) {
                holder.stamp = holder.chunkLock.lock.writeLock();
            }
            return swapSection(level, pair, sections, expected, value, layer);
        } finally {
            chunks.computeIfPresent(pair, (k, lock) -> {
                lock.lock.unlockWrite(holder.stamp);
                lock.writeWaiting = false;
                return null;
            });
        }
    }

    private static boolean swapSection(
            ServerLevel level, IntPair pair, LevelChunkSection[] sections, LevelChunkSection expected,
            LevelChunkSection value, int layer
    ) {
        boolean swapped = ReflectionUtils.compareAndSet(sections, expected, value, layer);
        if (swapped && expected != null) {
            SectionPos pos = SectionPos.of(pair.x(), (minY(level) >> 4) + layer, pair.z());
            if (Fawe.isMainThread()) {
                ModCompat.sectionReplaced(expected, pos);
            } else {
                level.getServer().execute(() -> ModCompat.sectionReplaced(expected, pos));
            }
        }
        return swapped;
    }

    // Chunks to send at the end of the tick: several writes to one chunk within a tick go out as one packet.
    private static final Map<ServerLevel, Set<IntPair>> PENDING_SENDS = Collections.synchronizedMap(new WeakHashMap<>());

    static void sendChunk(IntPair pair, ServerLevel level, int chunkX, int chunkZ) {
        PENDING_SENDS.computeIfAbsent(level, k -> ConcurrentHashMap.newKeySet()).add(pair);
    }

    /** End of server tick: one chunk packet per pending chunk, skipping chunks mid section swap until next tick. */
    static void flushChunkSends(MinecraftServer server) {
        for (ServerLevel level : server.getAllLevels()) {
            Set<IntPair> pending = PENDING_SENDS.get(level);
            if (pending == null || pending.isEmpty()) {
                continue;
            }
            ConcurrentHashMap<IntPair, ChunkSendLock> writes = sendingChunks(level);
            for (Iterator<IntPair> it = pending.iterator(); it.hasNext(); ) {
                IntPair pair = it.next();
                ChunkSendLock write = writes.get(pair);
                if (write != null && (write.writeWaiting || write.lock.isWriteLocked())) {
                    continue;
                }
                it.remove();
                // getChunkNow, not ChunkHolder.getTickingChunk: C2ME's no-tick view distance leaves visible chunks non-ticking
                LevelChunk levelChunk = level.getChunkSource().getChunkNow(pair.x(), pair.z());
                if (levelChunk == null) {
                    continue;
                }
                ClientboundLevelChunkWithLightPacket packet =
                        new ClientboundLevelChunkWithLightPacket(levelChunk, level.getLightEngine(), null, null);
                level.getChunkSource().chunkMap.getPlayers(levelChunk.getPos(), false)
                        .forEach(p -> p.connection.send(packet));
            }
        }
    }

    // ---- Entities / NBT ----

    static List<Entity> getEntities(LevelChunk chunk) {
        ServerLevel level = (ServerLevel) chunk.getLevel();
        return level.entityManager.sectionStorage
                .getExistingSectionsInChunk(chunk.getPos().pack())
                .flatMap(EntitySection::getEntities)
                .toList();
    }

    static TagValueOutput createOutput(RegistryAccess registryAccess) {
        return TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registryAccess);
    }

    static ValueInput createInput(RegistryAccess registryAccess, LinCompoundTag tag) {
        return TagValueInput.create(ProblemReporter.DISCARDING, registryAccess, NBTConverter.toNative(tag));
    }

    static FaweCompoundTag blockEntityToTag(net.minecraft.world.level.block.entity.BlockEntity blockEntity) {
        RegistryAccess registryAccess = blockEntity.getLevel().registryAccess();
        return FaweCompoundTag.of(() -> {
            TagValueOutput output = createOutput(registryAccess);
            blockEntity.saveWithId(output);
            return NBTConverter.fromNative(output.buildResult());
        });
    }

    static FaweCompoundTag entityToTag(Entity entity) {
        TagValueOutput output = createOutput(entity.level().registryAccess());
        entity.save(output);
        return FaweCompoundTag.of(NBTConverter.fromNative(output.buildResult()));
    }

}
