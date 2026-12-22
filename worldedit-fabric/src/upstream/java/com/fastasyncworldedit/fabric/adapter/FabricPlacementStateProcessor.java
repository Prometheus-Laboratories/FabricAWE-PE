package com.fastasyncworldedit.fabric.adapter;

import com.fastasyncworldedit.core.extent.processor.PlacementStateProcessor;
import com.fastasyncworldedit.core.wrappers.WorldWrapper;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.fabric.FabricWorld;
import com.sk89q.worldedit.function.mask.BlockTypeMask;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.math.Vector3;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.util.Direction;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypesCache;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Fabric side of FAWE's block "fixing" (//fixblocks, //updateblocks): vanilla placement rules against the edit. */
public class FabricPlacementStateProcessor extends PlacementStateProcessor {

    private final FabricLevelProxy proxyLevel;
    private final FabricMutableBlockPlaceContext placeContext;

    public FabricPlacementStateProcessor(Extent extent, BlockTypeMask mask, Region region) {
        super(extent, mask, region);
        World world = getWorldFromExtent(extent);
        if (world instanceof WorldWrapper wrapper) {
            world = wrapper.getParent();
        }
        this.proxyLevel = FabricLevelProxy.create((ServerLevel) ((FabricWorld) world).getWorld(), this);
        this.placeContext = new FabricMutableBlockPlaceContext(proxyLevel);
    }

    private FabricPlacementStateProcessor(
            Extent extent,
            BlockTypeMask mask,
            Map<SecondPass, Character> crossChunkSecondPasses,
            ServerLevel serverLevel,
            ThreadLocal<PlacementStateProcessor> threadProcessors,
            Region region,
            AtomicBoolean finished
    ) {
        super(extent, mask, crossChunkSecondPasses, threadProcessors, region, finished);
        this.proxyLevel = FabricLevelProxy.create(serverLevel, this);
        this.placeContext = new FabricMutableBlockPlaceContext(proxyLevel);
    }

    @Override
    protected char getStateAtFor(
            int x,
            int y,
            int z,
            BlockState state,
            Vector3 clickPos,
            Direction clickedFaceDirection,
            BlockVector3 clickedBlock
    ) {
        net.minecraft.world.level.block.Block block = FabricNMS.ordinalToState(state.getOrdinal()).getBlock();
        net.minecraft.core.Direction side = net.minecraft.core.Direction.valueOf(clickedFaceDirection.toString());
        net.minecraft.world.level.block.state.BlockState newState = block.getStateForPlacement(placeContext.withSetting(
                new BlockHitResult(
                        new Vec3(clickPos.x(), clickPos.y(), clickPos.z()),
                        side,
                        new BlockPos(clickedBlock.x(), clickedBlock.y(), clickedBlock.z()),
                        false
                ),
                side.getOpposite()
        ));
        return newState == null ? BlockTypesCache.ReservedIDs.AIR : FabricNMS.adaptToChar(newState);
    }

    @Override
    @Nullable
    public Extent construct(Extent child) {
        if (child == getExtent()) {
            return this;
        }
        return new FabricPlacementStateProcessor(child, mask, region);
    }

    @Override
    public PlacementStateProcessor fork() {
        return new FabricPlacementStateProcessor(
                extent,
                mask,
                postCompleteSecondPasses,
                proxyLevel.serverLevel(),
                threadProcessors,
                region,
                finished
        );
    }

}
