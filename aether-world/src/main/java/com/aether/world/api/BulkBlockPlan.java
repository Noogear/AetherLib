package com.aether.world.api;

import org.bukkit.block.data.BlockData;

import java.util.List;
import java.util.Map;
import java.util.Objects;

public record BulkBlockPlan(List<BlockWrite> blocks, List<BlockEntityWrite> blockEntities,
                            List<EntityWrite> entities, List<BiomeFillOptions> biomes) {
    public BulkBlockPlan {
        blocks = List.copyOf(blocks);
        blockEntities = List.copyOf(blockEntities);
        entities = List.copyOf(entities);
        biomes = List.copyOf(biomes);
    }

    public record BlockWrite(int x, int y, int z, BlockData data) {
        public BlockWrite {
            Objects.requireNonNull(data, "data");
        }
    }

    public record BlockEntityWrite(int x, int y, int z, String id, Map<String, Object> nbt) {
        public BlockEntityWrite {
            Objects.requireNonNull(id, "id");
            nbt = Map.copyOf(nbt);
        }
    }

    public record EntityWrite(double x, double y, double z, String id, Map<String, Object> nbt) {
        public EntityWrite {
            Objects.requireNonNull(id, "id");
            nbt = Map.copyOf(nbt);
        }
    }
}
