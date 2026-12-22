package com.fastasyncworldedit.fabric.adapter;

import com.fastasyncworldedit.core.util.ReflectionUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.enginehub.linbus.tree.LinCompoundTag;

import javax.annotation.Nullable;

/**
 * A world that answers block reads from a {@link FabricPlacementStateProcessor}, so vanilla getStateForPlacement sees
 * the edit's blocks. Allocated without a constructor, like FAWE's Paper adapter: only the overridden methods work.
 */
public class FabricLevelProxy extends ServerLevel {

    private ServerLevel serverLevel;
    private FabricPlacementStateProcessor processor;

    @SuppressWarnings("DataFlowIssue")
    private FabricLevelProxy() {
        super(null, null, null, null, null, null, null, true);
        throw new IllegalStateException("Cannot be instantiated");
    }

    static FabricLevelProxy create(ServerLevel serverLevel, FabricPlacementStateProcessor processor) {
        FabricLevelProxy level;
        try {
            level = (FabricLevelProxy) ReflectionUtils.getUnsafe().allocateInstance(FabricLevelProxy.class);
        } catch (InstantiationException e) {
            throw new RuntimeException(e);
        }
        level.serverLevel = serverLevel;
        level.processor = processor;
        return level;
    }

    ServerLevel serverLevel() {
        return serverLevel;
    }

    @Nullable
    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        if (pos.getX() == Integer.MAX_VALUE) {
            return null;
        }
        LinCompoundTag tag = processor.getTileAt(pos.getX(), pos.getY(), pos.getZ());
        if (tag == null) {
            return null;
        }
        BlockState state = getBlockState(pos);
        if (!(state.getBlock() instanceof EntityBlock entityBlock)) {
            return null;
        }
        BlockEntity blockEntity = entityBlock.newBlockEntity(pos, state);
        if (blockEntity != null) {
            blockEntity.loadWithComponents(FabricNMS.createInput(serverLevel.registryAccess(), tag));
        }
        return blockEntity;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        if (pos.getX() == Integer.MAX_VALUE) {
            return Blocks.AIR.defaultBlockState();
        }
        return FabricNMS.ordinalToState(processor.getBlockStateAt(pos.getX(), pos.getY(), pos.getZ()).getOrdinal());
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        if (pos.getX() == Integer.MAX_VALUE) {
            return Fluids.EMPTY.defaultFluidState();
        }
        return getBlockState(pos).getFluidState();
    }

    @Override
    public boolean isWaterAt(BlockPos pos) {
        return getFluidState(pos).is(FluidTags.WATER);
    }

    @Override
    public int getHeight() {
        return serverLevel.getHeight();
    }

    @Override
    public int getMinY() {
        return serverLevel.getMinY();
    }

    @Override
    public int getMaxY() {
        return serverLevel.getMaxY();
    }

    @Override
    public boolean isInsideBuildHeight(int y) {
        return serverLevel.isInsideBuildHeight(y);
    }

    @Override
    public boolean isOutsideBuildHeight(BlockPos pos) {
        return serverLevel.isOutsideBuildHeight(pos);
    }

    @Override
    public boolean isOutsideBuildHeight(int y) {
        return serverLevel.isOutsideBuildHeight(y);
    }

    @Override
    public WorldBorder getWorldBorder() {
        return serverLevel.getWorldBorder();
    }

    @Override
    public RegistryAccess registryAccess() {
        return serverLevel.registryAccess();
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return serverLevel.enabledFeatures();
    }

}
