package io.github.wuhanhao456.wayfellow.forge.client.model;

import io.github.wuhanhao456.wayfellow.forge.model.BedrockGeometry;
import io.github.wuhanhao456.wayfellow.forge.model.CompanionModelPackage;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class BakedCompanionModelTest {
    private static CompanionModelPackage model(String geometry) throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("m.geo.json", geometry.getBytes(StandardCharsets.UTF_8));
        byte[] png = new byte[33];
        byte[] header = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0, 0, 64, 0, 0, 0, 64};
        System.arraycopy(header, 0, png, 0, header.length);
        files.put("m.png", png);
        return CompanionModelPackage.read(files);
    }

    @Test
    void bakesHeadLikeTheVanillaSkinLayout() throws Exception {
        BakedCompanionModel baked = BakedCompanionModel.bake(model("""
            {"format_version": "1.12.0", "minecraft:geometry": [{
              "description": {"identifier": "geometry.h", "texture_width": 64, "texture_height": 64},
              "bones": [
                {"name": "body", "pivot": [0, 24, 0]},
                {"name": "head", "parent": "body", "pivot": [2, 24, 0], "rotation": [10, 20, 30],
                 "cubes": [{"origin": [-4, 24, -4], "size": [8, 8, 8], "uv": [0, 0]}]}
              ]}]}
            """));
        assertEquals(2, baked.bones.length);
        assertEquals(1, baked.roots.length);
        BakedCompanionModel.Bone head = baked.bones[baked.bone("head")];
        assertEquals(0, head.parent);
        // Pivots mirror X; rotations negate X and Y, as in Blockbench and GeckoLib.
        assertEquals(-2 / 16F, head.pivotX, 1e-6);
        assertEquals(24 / 16F, head.pivotY, 1e-6);
        assertEquals(Math.toRadians(-10), head.restX, 1e-6);
        assertEquals(Math.toRadians(-20), head.restY, 1e-6);
        assertEquals(Math.toRadians(30), head.restZ, 1e-6);
        assertEquals(6, head.quadCount());
        // North (front) face: the face texture at (8, 8)-(16, 16) of a 64x64 skin.
        float[] north = quad(head, 2);
        float minU = Float.MAX_VALUE;
        float maxU = 0;
        float minV = Float.MAX_VALUE;
        float maxV = 0;
        for (int v = 0; v < 4; v++) {
            minU = Math.min(minU, north[v * 5 + 3]);
            maxU = Math.max(maxU, north[v * 5 + 3]);
            minV = Math.min(minV, north[v * 5 + 4]);
            maxV = Math.max(maxV, north[v * 5 + 4]);
            assertEquals(-4 / 16F, north[v * 5 + 2], 1e-6);
        }
        assertEquals(8 / 64F, minU, 1e-6);
        assertEquals(16 / 64F, maxU, 1e-6);
        assertEquals(8 / 64F, minV, 1e-6);
        assertEquals(16 / 64F, maxV, 1e-6);
        assertEquals(-1, north[22], 1e-6);
    }

    @Test
    void findsHandLocators() throws Exception {
        BakedCompanionModel baked = BakedCompanionModel.bake(model("""
            {"format_version": "1.12.0", "minecraft:geometry": [{
              "description": {"identifier": "geometry.h", "texture_width": 64, "texture_height": 64},
              "bones": [
                {"name": "arm", "pivot": [0, 0, 0], "cubes": [{"origin": [0, 0, 0], "size": [1, 1, 1], "uv": [0, 0]}]},
                {"name": "RightHandLocator", "parent": "arm", "pivot": [1, 2, 3]},
                {"name": "leftItem", "pivot": [0, 0, 0]}
              ]}]}
            """));
        assertEquals(1, baked.rightHandBone);
        assertEquals(2, baked.leftHandBone);
    }

    @Test
    void perFaceUvSkipsMissingFaces() {
        BedrockGeometry.Cube cube = new BedrockGeometry.Cube(
            new float[] {0, 0, 0}, new float[] {2, 2, 2}, 0, false, new float[3], new float[3], null,
            Map.of("up", new BedrockGeometry.FaceUv(0, 0, 2, 2))
        );
        List<float[]> quads = new ArrayList<>();
        BakedCompanionModel.bakeCube(cube, 16, 16, quads);
        assertEquals(1, quads.size());
        assertEquals(1, quads.get(0)[21], 1e-6);
    }

    private static float[] quad(BakedCompanionModel.Bone bone, int index) {
        float[] out = new float[BakedCompanionModel.QUAD_FLOATS];
        System.arraycopy(bone.quads, index * BakedCompanionModel.QUAD_FLOATS, out, 0, out.length);
        return out;
    }
}
