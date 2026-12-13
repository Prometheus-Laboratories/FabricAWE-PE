package com.fastasyncworldedit.fabric;

import com.fastasyncworldedit.core.queue.IChunk;
import com.fastasyncworldedit.core.queue.IChunkGet;
import com.fastasyncworldedit.core.queue.IChunkSet;
import com.fastasyncworldedit.core.regions.FaweMask;
import com.fastasyncworldedit.core.regions.FaweMaskManager;
import com.fastasyncworldedit.core.util.TaskManager;
import com.sk89q.worldedit.entity.Player;
import com.sk89q.worldedit.fabric.FabricWorldEdit;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import xaero.pac.common.claims.player.api.IPlayerChunkClaimAPI;
import xaero.pac.common.claims.player.api.IPlayerClaimPosListAPI;
import xaero.pac.common.claims.player.api.IPlayerDimensionClaimsAPI;
import xaero.pac.common.server.api.OpenPACServerAPI;

import java.util.List;
import java.util.UUID;

/**
 * Region restrictions from Open Parties and Claims: a player may edit everywhere except chunks claimed by others that
 * OPAC would not let them build in (MEMBER mode), or except every chunk they don't own themselves (OWNER mode).
 * Players need the {@code fawe.opac} permission, and {@code fawe.bypass.regions} skips the check.
 */
public class OpacMaskManager extends FaweMaskManager {

    // claims are snapshotted per mask; re-read them this often so new claims and trust changes apply
    private static final long REFRESH_MILLIS = 5000;

    public OpacMaskManager() {
        super("opac");
    }

    @Override
    public FaweMask getMask(Player player, MaskType type, boolean isWhitelist) {
        if (!isWhitelist) {
            return null;
        }
        MinecraftServer server = FabricWorldEdit.LIFECYCLED_SERVER.value().orElse(null);
        if (server == null) {
            return null;
        }
        UUID uuid = player.getUniqueId();
        // OPAC's claim maps belong to the server thread
        LongSet forbidden = TaskManager.taskManager().sync(() -> forbiddenChunks(server, uuid, type));
        if (forbidden == null) {
            return null;
        }
        long created = System.currentTimeMillis();
        return new FaweMask(new ClaimsRegion(forbidden)) {
            @Override
            public boolean isValid(Player p, MaskType t) {
                return t == type && System.currentTimeMillis() - created < REFRESH_MILLIS;
            }
        };
    }

    private static LongSet forbiddenChunks(MinecraftServer server, UUID uuid, MaskType type) {
        ServerPlayer serverPlayer = server.getPlayerList().getPlayer(uuid);
        if (serverPlayer == null) {
            return null;
        }
        ResourceLocation dimension = serverPlayer.level().dimension().location();
        OpenPACServerAPI api = OpenPACServerAPI.get(server);
        LongSet forbidden = new LongOpenHashSet();
        api.getServerClaimsManager().getPlayerInfoStream().forEach(info -> {
            IPlayerDimensionClaimsAPI claims = info.getDimension(dimension);
            if (claims == null) {
                return;
            }
            claims.getStream().forEach(group -> addIfForbidden(api, serverPlayer, uuid, type, dimension, group, forbidden));
        });
        return forbidden;
    }

    // every chunk in a group shares one claim state (owner + sub-config), so one access check covers the group
    private static void addIfForbidden(
            OpenPACServerAPI api, ServerPlayer player, UUID uuid, MaskType type, ResourceLocation dimension,
            IPlayerClaimPosListAPI group, LongSet forbidden
    ) {
        List<ChunkPos> chunks = group.getStream().toList();
        if (chunks.isEmpty()) {
            return;
        }
        IPlayerChunkClaimAPI claim = group.getClaimState();
        ChunkPos first = chunks.get(0);
        boolean allowed = type == MaskType.OWNER
                ? uuid.equals(claim.getPlayerId())
                : api.getChunkProtection().hasChunkAccess(player, dimension, first.x, first.z);
        if (!allowed) {
            for (ChunkPos pos : chunks) {
                forbidden.add(key(pos.x, pos.z));
            }
        }
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    /** Everywhere except a set of chunks. */
    static final class ClaimsRegion extends CuboidRegion {

        private final LongSet forbidden;

        ClaimsRegion(LongSet forbidden) {
            super(BlockVector3.at(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE),
                    BlockVector3.at(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
            this.forbidden = forbidden;
        }

        @Override
        public boolean isGlobal() {
            return forbidden.isEmpty();
        }

        @Override
        public boolean contains(BlockVector3 position) {
            return contains(position.x(), position.z());
        }

        @Override
        public boolean contains(int x, int y, int z) {
            return contains(x, z);
        }

        @Override
        public boolean contains(int x, int z) {
            return containsChunk(x >> 4, z >> 4);
        }

        @Override
        public boolean containsChunk(int chunkX, int chunkZ) {
            return !forbidden.contains(key(chunkX, chunkZ));
        }

        @Override
        public boolean containsEntireCuboid(int bx, int tx, int by, int ty, int bz, int tz) {
            for (int cx = bx >> 4; cx <= tx >> 4; cx++) {
                for (int cz = bz >> 4; cz <= tz >> 4; cz++) {
                    if (!containsChunk(cx, cz)) {
                        return false;
                    }
                }
            }
            return true;
        }

        @Override
        public IChunkSet processSet(IChunk chunk, IChunkGet get, IChunkSet set) {
            return containsChunk(chunk.getX(), chunk.getZ()) ? set : null;
        }

        @Override
        public IChunkSet processSet(IChunk chunk, IChunkGet get, IChunkSet set, boolean asBlacklist) {
            boolean inside = containsChunk(chunk.getX(), chunk.getZ());
            return inside != asBlacklist ? set : null;
        }

    }

}
