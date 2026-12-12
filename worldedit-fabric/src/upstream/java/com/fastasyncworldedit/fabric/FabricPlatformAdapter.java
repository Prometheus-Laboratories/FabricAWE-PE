package com.fastasyncworldedit.fabric;

import com.fastasyncworldedit.fabric.adapter.FabricGetBlocks;

import com.fastasyncworldedit.core.FAWEPlatformAdapterImpl;
import com.fastasyncworldedit.core.queue.IChunkGet;

public class FabricPlatformAdapter implements FAWEPlatformAdapterImpl {

    @Override
    public void sendChunk(IChunkGet chunk, int mask, boolean lighting) {
        if (chunk instanceof FabricGetBlocks getBlocks) {
            getBlocks.send();
        }
    }
}
