package com.aether.world;

import com.aether.world.schematic.SpongeSchematicCodec;
import com.aether.world.schematic.SnbtCodec;


import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class SpongeSchematicNbtTest {

    @Test
    void spongeV2RoundTripsBlockEntitiesChestSignAndSpawner(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("nbt_test.schem");
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:air", 0);
        palette.put("minecraft:chest", 1);
        palette.put("minecraft:oak_sign", 2);
        palette.put("minecraft:spawner", 3);

        // 3x1x1 schematic
        byte[] data = new byte[]{1, 2, 3};

        Map<String, Object> item0 = new LinkedHashMap<>();
        item0.put("Slot", (byte) 0);
        item0.put("id", "minecraft:lava_bucket");
        item0.put("count", 1);

        Map<String, Object> item1 = new LinkedHashMap<>();
        item1.put("Slot", (byte) 1);
        item1.put("id", "minecraft:ice");
        item1.put("count", 2);

        var chestBe = new SpongeSchematicCodec.ParsedBlockEntity(
                -1, 0, 0, "minecraft:chest", Map.of("Items", List.of(item0, item1))
        );
        var signBe = new SpongeSchematicCodec.ParsedBlockEntity(
                0, 0, 0, "minecraft:sign",
                Map.of("front_text", Map.of("messages", List.of("\"Welcome\"", "\"Line 2\"")))
        );
        var spawnerBe = new SpongeSchematicCodec.ParsedBlockEntity(
                1, 0, 0, "minecraft:mob_spawner",
                Map.of("SpawnData", Map.of("entity", Map.of("id", "minecraft:pig")))
        );

        SpongeSchematicCodec.writeSpongeV3(
                file, 3, 1, 1, -1, 0, 0, palette, data,
                List.of(chestBe, signBe, spawnerBe), List.of(), null, null, null
        );

        SpongeSchematicCodec.ParsedSchematic parsed = SpongeSchematicCodec.read(file);
        assertEquals(3, parsed.nonAirVoxels().size());
        assertEquals(3, parsed.blockEntities().size());

        var parsedChest = parsed.blockEntities().get(0);
        assertEquals(-1, parsedChest.dx());
        assertEquals("minecraft:chest", parsedChest.id());
        assertInstanceOf(List.class, parsedChest.nbt().get("Items"));
        List<?> items = (List<?>) parsedChest.nbt().get("Items");
        assertEquals(2, items.size());

        var parsedSign = parsed.blockEntities().get(1);
        assertEquals(0, parsedSign.dx());
        assertEquals("Welcome", AetherWorldEngine.extractPlainSignText("\"Welcome\""));
        assertEquals("Hello", AetherWorldEngine.extractPlainSignText("{\"text\":\"Hello\"}"));

        var parsedSpawner = parsed.blockEntities().get(2);
        assertEquals(1, parsedSpawner.dx());
        assertEquals("minecraft:mob_spawner", parsedSpawner.id());
    }

    @Test
    void spongeV3BlockEntitiesAndEntitiesParseCleanly(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("v3_test.schem");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))) {
            out.writeByte(10); // TAG_COMPOUND
            writeStr(out, "");

            out.writeByte(10); // Schematic wrapper
            writeStr(out, "Schematic");
            writeInt(out, "Version", 3);
            writeShort(out, "Width", (short) 1);
            writeShort(out, "Height", (short) 1);
            writeShort(out, "Length", (short) 1);
            writeIntArr(out, "Offset", new int[]{0, 0, 0});

            out.writeByte(10); // Blocks
            writeStr(out, "Blocks");
            out.writeByte(10); // Palette
            writeStr(out, "Palette");
            writeInt(out, "minecraft:chest", 0);
            out.writeByte(0);
            out.writeByte(7); // Data byte array
            writeStr(out, "Data");
            out.writeInt(1);
            out.writeByte(0);

            // Blocks.BlockEntities
            out.writeByte(9);
            writeStr(out, "BlockEntities");
            out.writeByte(10);
            out.writeInt(1);
            writeIntArr(out, "Pos", new int[]{0, 0, 0});
            writeStrTag(out, "Id", "minecraft:chest");
            out.writeByte(10);
            writeStr(out, "Data");
            writeStrTag(out, "CustomName", "\"Starter\"");
            out.writeByte(0);
            out.writeByte(0);

            out.writeByte(0); // end Blocks

            // Entities list
            out.writeByte(9);
            writeStr(out, "Entities");
            out.writeByte(10);
            out.writeInt(1);
            out.writeByte(9); // Pos list of double
            writeStr(out, "Pos");
            out.writeByte(6);
            out.writeInt(3);
            out.writeDouble(0.5);
            out.writeDouble(1.0);
            out.writeDouble(0.5);
            writeStrTag(out, "Id", "minecraft:cow");
            out.writeByte(0);

            out.writeByte(0); // end Schematic
            out.writeByte(0); // end root
        }

        SpongeSchematicCodec.ParsedSchematic parsed = SpongeSchematicCodec.read(file);
        assertEquals(3, parsed.version());
        assertEquals(1, parsed.blockEntities().size());
        assertEquals("\"Starter\"", parsed.blockEntities().getFirst().nbt().get("CustomName"));
        assertEquals(1, parsed.entities().size());
        assertEquals("minecraft:cow", parsed.entities().getFirst().id());
        assertEquals(0.5, parsed.entities().getFirst().dx());
    }

    @Test
    void spongeV2BiomesAirVoxelsMetadataAndEntitiesRoundTrip(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("rich_v2.schem");
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:air", 0);
        palette.put("minecraft:stone", 1);
        palette.put("minecraft:oak_sign", 2);

        // 2x1x2 = 4 blocks: (0,0)=air, (1,0)=stone, (0,1)=oak_sign, (1,1)=air
        byte[] blockData = new byte[]{0, 1, 2, 0};

        var signBe = new SpongeSchematicCodec.ParsedBlockEntity(
                -1, 0, 0, "minecraft:sign",
                Map.of(
                        "is_waxed", (byte) 1,
                        "front_text", Map.of(
                                "has_glowing_text", (byte) 1,
                                "messages", List.of("{\"text\":\"Rich\"}")
                        )
                )
        );
        var chestBe = new SpongeSchematicCodec.ParsedBlockEntity(
                0, 0, -1, "minecraft:chest",
                Map.of("AetherItemBytes", Map.of("0", new byte[]{1, 2, 3, 4}))
        );

        var villager = new SpongeSchematicCodec.ParsedEntity(
                0.5, 1.0, 0.5, "minecraft:villager",
                Map.of("Profession", "minecraft:farmer", "CustomName", "\"Guide\"")
        );
        var stand = new SpongeSchematicCodec.ParsedEntity(
                1.5, 1.0, 1.5, "minecraft:armor-stand",
                Map.of("ShowArms", (byte) 1, "NoGravity", (byte) 1)
        );

        Map<String, Integer> biomePalette = new LinkedHashMap<>();
        biomePalette.put("minecraft:plains", 0);
        biomePalette.put("minecraft:cherry_grove", 1);
        byte[] biomeData = new byte[]{0, 1, 1, 0};
        Map<String, Object> metadata = Map.of("Name", "Cherry Starter", "Author", "AetherSky");

        SpongeSchematicCodec.writeSpongeV3(
                file, 2, 1, 2, -1, 0, -1,
                palette, blockData,
                List.of(signBe, chestBe),
                List.of(villager, stand),
                biomePalette, biomeData, metadata
        );

        SpongeSchematicCodec.ParsedSchematic parsed = SpongeSchematicCodec.read(file);
        assertEquals(3, parsed.version());
        assertEquals(2, parsed.nonAirVoxels().size());
        assertEquals(2, parsed.airVoxels().size());
        assertEquals(2, parsed.blockEntities().size());
        assertEquals(2, parsed.entities().size());
        assertEquals(4, parsed.biomes().size());
        assertEquals("minecraft:cherry_grove", parsed.biomes().get(1).biomeKey());
        assertEquals("Cherry Starter", parsed.metadata().get("Name"));
        assertInstanceOf(Map.class, parsed.blockEntities().get(1).nbt().get("AetherItemBytes"));
    }

    @Test
    void snbtConverterSerializesItemComponentsAndEntityNbtCleanly() {
        String itemSpec = SnbtCodec.toItemComponentSpec("diamond_sword", Map.of(
                "minecraft:custom_name", "\"Starter Blade\"",
                "minecraft:unbreakable", Map.of("show_in_tooltip", true),
                "AetherIgnored", "nope"
        ));
        assertTrue(itemSpec.startsWith("minecraft:diamond_sword["));
        assertTrue(itemSpec.contains("minecraft:custom_name=\"\\\"Starter Blade\\\"\""));
        assertTrue(itemSpec.contains("minecraft:unbreakable={show_in_tooltip:1b}"));
        assertFalse(itemSpec.contains("AetherIgnored"));

        String entSnbt = SnbtCodec.toEntitySnbt("cow", Map.of(
                "Pos", List.of(1.0, 2.0, 3.0),
                "UUID", new int[]{1, 2, 3, 4},
                "Age", -24000,
                "Silent", (byte) 1,
                "AetherSnapshot", "skip"
        ));
        assertTrue(entSnbt.contains("id:\"minecraft:cow\""));
        assertTrue(entSnbt.contains("Age:-24000"));
        assertTrue(entSnbt.contains("Silent:1b"));
        assertFalse(entSnbt.contains("Pos:"));
        assertFalse(entSnbt.contains("UUID:"));
        assertFalse(entSnbt.contains("AetherSnapshot"));
    }

    @Test
    void spongeV3RoundTrips3dBiomesBlockEntitiesEntitiesAndMetadata(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("v3_roundtrip.schem");
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:air", 0);
        palette.put("minecraft:stone", 1);
        byte[] blockData = new byte[]{1, 0, 1, 1}; // 2x2x1

        Map<String, Integer> biomePalette = new LinkedHashMap<>();
        biomePalette.put("minecraft:plains", 0);
        biomePalette.put("minecraft:cherry_grove", 1);
        byte[] biomeData = new byte[]{0, 1, 1, 0};

        var be = new SpongeSchematicCodec.ParsedBlockEntity(0, 0, 0, "minecraft:chest", Map.of("CustomName", "\"Box\""));
        var ent = new SpongeSchematicCodec.ParsedEntity(0.5, 1.0, 0.5, "minecraft:cow", Map.of("Age", -100));
        SpongeSchematicCodec.writeSpongeV3(
                file, 2, 2, 1, 0, 0, 0,
                palette, blockData, List.of(be), List.of(ent),
                biomePalette, biomeData, Map.of("AetherSpawnYaw", 90.0f)
        );

        SpongeSchematicCodec.ParsedSchematic parsed = SpongeSchematicCodec.read(file);
        assertEquals(3, parsed.version());
        assertEquals(3, parsed.nonAirVoxels().size());
        assertEquals(1, parsed.airVoxels().size());
        assertEquals(4, parsed.biomes().size());
        assertEquals("minecraft:cherry_grove", parsed.biomes().get(1).biomeKey());
        assertEquals(1, parsed.biomes().get(2).dy());
        assertEquals(1, parsed.blockEntities().size());
        assertEquals("\"Box\"", parsed.blockEntities().getFirst().nbt().get("CustomName"));
        assertEquals(1, parsed.entities().size());
        assertEquals("minecraft:cow", parsed.entities().getFirst().id());
    }

    @Test
    void readerRejectsMalformedDimensionsTruncatedOrTrailingDataAndOversizedTags(@TempDir Path tempDir) throws Exception {
        // 1. Int-overflow dimensions (40000 * 40000 * 4 > Integer.MAX_VALUE)
        Path overflowFile = tempDir.resolve("overflow.schem");
        writeMinimalV2(overflowFile, (short) 30000, (short) 30000, (short) 30000, new byte[]{0});
        assertThrows(java.io.IOException.class, () -> SpongeSchematicCodec.read(overflowFile));

        // 2. Truncated BlockData (2x1x1 = 2 voxels, only 1 byte)
        Path truncatedFile = tempDir.resolve("truncated.schem");
        writeMinimalV2(truncatedFile, (short) 2, (short) 1, (short) 1, new byte[]{0});
        assertThrows(java.io.IOException.class, () -> SpongeSchematicCodec.read(truncatedFile));

        // 3. Trailing bytes in BlockData (1x1x1 = 1 voxel, 2 bytes)
        Path trailingFile = tempDir.resolve("trailing.schem");
        writeMinimalV2(trailingFile, (short) 1, (short) 1, (short) 1, new byte[]{0, 0});
        assertThrows(java.io.IOException.class, () -> SpongeSchematicCodec.read(trailingFile));

        // 4. Negative / oversized TAG_BYTE_ARRAY length
        Path badArrFile = tempDir.resolve("bad_arr.schem");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(badArrFile))))) {
            out.writeByte(10);
            writeStr(out, "Schematic");
            out.writeByte(7);
            writeStr(out, "BlockData");
            out.writeInt(-5);
            out.writeByte(0);
        }
        assertThrows(java.io.IOException.class, () -> SpongeSchematicCodec.read(badArrFile));

        // 5. Deeply nested NBT (>64)
        Path deepFile = tempDir.resolve("deep.schem");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(deepFile))))) {
            for (int i = 0; i < 70; i++) {
                out.writeByte(10);
                writeStr(out, "n");
            }
            for (int i = 0; i < 70; i++) {
                out.writeByte(0);
            }
        }
        assertThrows(java.io.IOException.class, () -> SpongeSchematicCodec.read(deepFile));
    }

    private static void writeMinimalV2(Path file, short w, short h, short l, byte[] blockData) throws Exception {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))) {
            out.writeByte(10);
            writeStr(out, "Schematic");
            writeInt(out, "Version", 2);
            writeShort(out, "Width", w);
            writeShort(out, "Height", h);
            writeShort(out, "Length", l);
            out.writeByte(10);
            writeStr(out, "Palette");
            writeInt(out, "minecraft:air", 0);
            out.writeByte(0);
            out.writeByte(7);
            writeStr(out, "BlockData");
            out.writeInt(blockData.length);
            out.write(blockData);
            out.writeByte(0);
        }
    }

    private static void writeStr(DataOutputStream out, String s) throws Exception {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeShort(b.length);
        out.write(b);
    }

    private static void writeStrTag(DataOutputStream out, String k, String v) throws Exception {
        out.writeByte(8);
        writeStr(out, k);
        writeStr(out, v);
    }

    private static void writeShort(DataOutputStream out, String k, short v) throws Exception {
        out.writeByte(2);
        writeStr(out, k);
        out.writeShort(v);
    }

    private static void writeInt(DataOutputStream out, String k, int v) throws Exception {
        out.writeByte(3);
        writeStr(out, k);
        out.writeInt(v);
    }

    private static void writeIntArr(DataOutputStream out, String k, int[] arr) throws Exception {
        out.writeByte(11);
        writeStr(out, k);
        out.writeInt(arr.length);
        for (int i : arr) {
            out.writeInt(i);
        }
    }
}
