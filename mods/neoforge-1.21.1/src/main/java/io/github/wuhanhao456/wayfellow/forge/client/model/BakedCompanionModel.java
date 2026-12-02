package io.github.wuhanhao456.wayfellow.forge.client.model;

import io.github.wuhanhao456.wayfellow.forge.model.BedrockAnimation;
import io.github.wuhanhao456.wayfellow.forge.model.BedrockGeometry;
import io.github.wuhanhao456.wayfellow.forge.model.CompanionModelPackage;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A Bedrock geometry baked into quads in render space (blocks, Y up, X mirrored from Bedrock),
 * using the same axis conventions as Blockbench and GeckoLib so models look the way their
 * authors saw them: pivots and origins mirror X, bone and cube rotations negate X and Y.
 */
public final class BakedCompanionModel {
    /** Per quad: 4 vertices x (x, y, z, u, v) followed by the normal (x, y, z). */
    static final int QUAD_FLOATS = 4 * 5 + 3;

    public final String name;
    public final Bone[] bones;
    public final int[] roots;
    public final Map<String, BedrockAnimation> animations;
    public final boolean allCutout;
    public final int rightHandBone;
    public final int leftHandBone;
    final Map<String, Integer> boneIndex;

    public static final class Bone {
        public final String name;
        public final int parent;
        /** Pivot in blocks, render space. */
        public final float pivotX;
        public final float pivotY;
        public final float pivotZ;
        /** Rest rotation in radians, render space. */
        public final float restX;
        public final float restY;
        public final float restZ;
        public final boolean visible;
        final float[] quads;
        int[] children = new int[0];

        Bone(String name, int parent, float[] pivot, float[] rotation, boolean visible, float[] quads) {
            this.name = name;
            this.parent = parent;
            this.pivotX = -pivot[0] / 16F;
            this.pivotY = pivot[1] / 16F;
            this.pivotZ = pivot[2] / 16F;
            this.restX = (float) Math.toRadians(-rotation[0]);
            this.restY = (float) Math.toRadians(-rotation[1]);
            this.restZ = (float) Math.toRadians(rotation[2]);
            this.visible = visible;
            this.quads = quads;
        }

        public int quadCount() {
            return quads.length / QUAD_FLOATS;
        }
    }

    private BakedCompanionModel(String name, List<Bone> bones, Map<String, BedrockAnimation> animations, boolean allCutout) {
        this.name = name;
        this.bones = bones.toArray(Bone[]::new);
        this.animations = animations;
        this.allCutout = allCutout;
        this.boneIndex = new HashMap<>();
        for (int i = 0; i < this.bones.length; i++) boneIndex.put(this.bones[i].name.toLowerCase(Locale.ROOT), i);
        List<Integer> rootList = new ArrayList<>();
        List<List<Integer>> children = new ArrayList<>();
        for (int i = 0; i < this.bones.length; i++) children.add(new ArrayList<>());
        for (int i = 0; i < this.bones.length; i++) {
            int parent = this.bones[i].parent;
            if (parent >= 0) children.get(parent).add(i);
            else rootList.add(i);
        }
        for (int i = 0; i < this.bones.length; i++) this.bones[i].children = children.get(i).stream().mapToInt(Integer::intValue).toArray();
        this.roots = rootList.stream().mapToInt(Integer::intValue).toArray();
        this.rightHandBone = firstBone("righthandlocator", "rightitem", "right_item");
        this.leftHandBone = firstBone("lefthandlocator", "leftitem", "left_item");
    }

    public int bone(String name) {
        Integer index = boneIndex.get(name.toLowerCase(Locale.ROOT));
        return index == null ? -1 : index;
    }

    int firstBone(String... names) {
        for (String name : names) {
            int index = bone(name);
            if (index >= 0) return index;
        }
        return -1;
    }

    public static BakedCompanionModel bake(CompanionModelPackage model) {
        BedrockGeometry geometry = model.geometry();
        List<BedrockGeometry.Bone> source = geometry.bones();
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < source.size(); i++) indices.put(source.get(i).name().toLowerCase(Locale.ROOT), i);
        // Bones are kept in file order; a parent that is missing or would form a cycle makes a root.
        int[] parents = new int[source.size()];
        for (int i = 0; i < source.size(); i++) {
            String parent = source.get(i).parent();
            Integer index = parent == null ? null : indices.get(parent.toLowerCase(Locale.ROOT));
            parents[i] = index == null || index == i ? -1 : index;
        }
        for (int i = 0; i < parents.length; i++) {
            int steps = 0;
            for (int p = parents[i]; p >= 0; p = parents[p]) {
                if (p == i || ++steps > parents.length) {
                    parents[i] = -1;
                    break;
                }
            }
        }
        float textureWidth = geometry.textureWidth();
        float textureHeight = geometry.textureHeight();
        List<Bone> bones = new ArrayList<>();
        for (int i = 0; i < source.size(); i++) {
            BedrockGeometry.Bone bone = source.get(i);
            List<float[]> quads = new ArrayList<>();
            for (BedrockGeometry.Cube cube : bone.cubes()) bakeCube(cube, textureWidth, textureHeight, quads);
            float[] packed = new float[quads.size() * QUAD_FLOATS];
            for (int q = 0; q < quads.size(); q++) System.arraycopy(quads.get(q), 0, packed, q * QUAD_FLOATS, QUAD_FLOATS);
            bones.add(new Bone(bone.name(), parents[i], bone.pivot(), bone.rotation(), !bone.neverRender(), packed));
        }
        return new BakedCompanionModel(model.name(), bones, model.animations(), model.allCutout());
    }

    private static final int WEST = 0;
    private static final int EAST = 1;
    private static final int NORTH = 2;
    private static final int SOUTH = 3;
    private static final int UP = 4;
    private static final int DOWN = 5;
    private static final float[][] NORMALS = {{-1, 0, 0}, {1, 0, 0}, {0, 0, -1}, {0, 0, 1}, {0, 1, 0}, {0, -1, 0}};
    private static final String[] FACE_NAMES = {"west", "east", "north", "south", "up", "down"};

    static void bakeCube(BedrockGeometry.Cube cube, float textureWidth, float textureHeight, List<float[]> out) {
        float[] origin = cube.origin();
        float[] size = cube.size();
        float inflate = cube.inflate() / 16F;
        float x0 = -(origin[0] + size[0]) / 16F - inflate;
        float y0 = origin[1] / 16F - inflate;
        float z0 = origin[2] / 16F - inflate;
        float x1 = x0 + size[0] / 16F + 2 * inflate;
        float y1 = y0 + size[1] / 16F + 2 * inflate;
        float z1 = z0 + size[2] / 16F + 2 * inflate;
        float[] p1 = {x0, y0, z0};
        float[] p2 = {x0, y0, z1};
        float[] p3 = {x0, y1, z0};
        float[] p4 = {x0, y1, z1};
        float[] p5 = {x1, y0, z0};
        float[] p6 = {x1, y0, z1};
        float[] p7 = {x1, y1, z0};
        float[] p8 = {x1, y1, z1};
        boolean mirror = cube.mirror();
        float[][][] vertices = new float[6][][];
        vertices[WEST] = mirror ? new float[][] {p7, p8, p6, p5} : new float[][] {p4, p3, p1, p2};
        vertices[EAST] = mirror ? new float[][] {p4, p3, p1, p2} : new float[][] {p7, p8, p6, p5};
        vertices[NORTH] = new float[][] {p3, p7, p5, p1};
        vertices[SOUTH] = new float[][] {p8, p4, p2, p6};
        vertices[UP] = new float[][] {p4, p8, p7, p3};
        vertices[DOWN] = new float[][] {p1, p5, p6, p2};

        float[][] uvs = new float[6][];
        if (cube.boxUv() != null) {
            float u = cube.boxUv()[0];
            float v = cube.boxUv()[1];
            float w = (float) Math.floor(size[0]);
            float h = (float) Math.floor(size[1]);
            float d = (float) Math.floor(size[2]);
            uvs[WEST] = new float[] {u + d + w, v + d, d, h};
            uvs[EAST] = new float[] {u, v + d, d, h};
            uvs[NORTH] = new float[] {u + d, v + d, w, h};
            uvs[SOUTH] = new float[] {u + d + w + d, v + d, w, h};
            uvs[UP] = new float[] {u + d, v, w, d};
            uvs[DOWN] = new float[] {u + d + w, v + d, w, -d};
        } else {
            for (int face = 0; face < 6; face++) {
                BedrockGeometry.FaceUv uv = cube.faces().get(FACE_NAMES[face]);
                if (uv != null) uvs[face] = new float[] {uv.u(), uv.v(), uv.width(), uv.height()};
            }
        }

        boolean rotated = cube.rotation()[0] != 0 || cube.rotation()[1] != 0 || cube.rotation()[2] != 0;
        Matrix4f transform = null;
        if (rotated) {
            float px = -cube.pivot()[0] / 16F;
            float py = cube.pivot()[1] / 16F;
            float pz = cube.pivot()[2] / 16F;
            transform = new Matrix4f()
                .translate(px, py, pz)
                .rotateZ((float) Math.toRadians(cube.rotation()[2]))
                .rotateY((float) Math.toRadians(-cube.rotation()[1]))
                .rotateX((float) Math.toRadians(-cube.rotation()[0]))
                .translate(-px, -py, -pz);
        }
        for (int face = 0; face < 6; face++) {
            if (uvs[face] == null) continue;
            float[] uv = uvs[face];
            if (uv[2] == 0 && uv[3] == 0) continue;
            float u1 = uv[0] / textureWidth;
            float v1 = uv[1] / textureHeight;
            float u2 = (uv[0] + uv[2]) / textureWidth;
            float v2 = (uv[1] + uv[3]) / textureHeight;
            float[][] corners = mirror
                ? new float[][] {{u1, v1}, {u2, v1}, {u2, v2}, {u1, v2}}
                : new float[][] {{u2, v1}, {u1, v1}, {u1, v2}, {u2, v2}};
            float[] quad = new float[QUAD_FLOATS];
            Vector3f point = new Vector3f();
            for (int corner = 0; corner < 4; corner++) {
                float[] p = vertices[face][corner];
                point.set(p[0], p[1], p[2]);
                if (transform != null) transform.transformPosition(point);
                int base = corner * 5;
                quad[base] = point.x;
                quad[base + 1] = point.y;
                quad[base + 2] = point.z;
                quad[base + 3] = corners[corner][0];
                quad[base + 4] = corners[corner][1];
            }
            Vector3f normal = new Vector3f(NORMALS[face][0], NORMALS[face][1], NORMALS[face][2]);
            if (mirror && (face == WEST || face == EAST)) normal.x = -normal.x;
            if (transform != null) transform.transformDirection(normal).normalize();
            quad[20] = normal.x;
            quad[21] = normal.y;
            quad[22] = normal.z;
            out.add(quad);
        }
    }
}
