package io.github.wuhanhao456.wayfellow.forge.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One Bedrock animation (format 1.8.0, as written by Blockbench and used by YSM). Channel values
 * stay in Bedrock units: degrees for rotation, pixels for position, factors for scale.
 */
public record BedrockAnimation(
    String name,
    Loop loop,
    double length,
    Map<String, BoneTimeline> bones,
    Molang.Expr animTimeUpdate,
    Molang.Expr blendWeight
) {
    public static final int MAX_ANIMATIONS = 1024;
    public static final int MAX_KEYFRAMES = 100_000;

    public enum Loop { ONCE, LOOP, HOLD }

    public enum Lerp { LINEAR, CATMULLROM, STEP }

    public record BoneTimeline(Channel rotation, Channel position, Channel scale) {
    }

    /** {@code pre} is the value arriving at the keyframe, {@code post} the value leaving it. */
    public record Keyframe(double time, Molang.Expr[] pre, Molang.Expr[] post, Lerp lerp) {
    }

    /** A channel is either one (possibly animated) value or a list of keyframes sorted by time. */
    public record Channel(Molang.Expr[] value, List<Keyframe> keyframes) {
        public boolean isEmpty() {
            return value == null && keyframes.isEmpty();
        }

        /** Evaluates the channel at {@code time} seconds into {@code out}. */
        public void sample(double time, Molang.Scope scope, double[] out) {
            if (value != null) {
                eval(value, scope, out);
                return;
            }
            int count = keyframes.size();
            if (count == 0) {
                out[0] = out[1] = out[2] = 0;
                return;
            }
            Keyframe first = keyframes.get(0);
            if (count == 1 || time <= first.time) {
                eval(time <= first.time ? first.pre : first.post, scope, out);
                return;
            }
            Keyframe last = keyframes.get(count - 1);
            if (time >= last.time) {
                eval(last.post, scope, out);
                return;
            }
            int index = 0;
            while (index + 1 < count && keyframes.get(index + 1).time <= time) index++;
            Keyframe from = keyframes.get(index);
            Keyframe to = keyframes.get(index + 1);
            double span = to.time - from.time;
            double t = span <= 0 ? 1 : (time - from.time) / span;
            if (from.lerp == Lerp.STEP) {
                eval(from.post, scope, out);
                return;
            }
            double[] a = new double[3];
            double[] b = new double[3];
            eval(from.post, scope, a);
            eval(to.pre, scope, b);
            if (from.lerp == Lerp.CATMULLROM || to.lerp == Lerp.CATMULLROM) {
                double[] before = new double[3];
                double[] after = new double[3];
                if (index > 0) eval(keyframes.get(index - 1).post, scope, before);
                else System.arraycopy(a, 0, before, 0, 3);
                if (index + 2 < count) eval(keyframes.get(index + 2).pre, scope, after);
                else System.arraycopy(b, 0, after, 0, 3);
                for (int i = 0; i < 3; i++) out[i] = catmullRom(before[i], a[i], b[i], after[i], t);
                return;
            }
            for (int i = 0; i < 3; i++) out[i] = a[i] + (b[i] - a[i]) * t;
        }
    }

    static double catmullRom(double p0, double p1, double p2, double p3, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        return 0.5 * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
    }

    static void eval(Molang.Expr[] value, Molang.Scope scope, double[] out) {
        out[0] = value[0].eval(scope);
        out[1] = value[1].eval(scope);
        out[2] = value[2].eval(scope);
    }

    /** Animations in one {@code *.animation.json} file, keyed by name in file order. */
    public static Map<String, BedrockAnimation> parseFile(JsonObject root) throws ModelFormatException {
        Map<String, BedrockAnimation> result = new LinkedHashMap<>();
        JsonObject animations = BedrockGeometry.object(root, "animations");
        if (animations == null) return result;
        int[] keyframeBudget = {MAX_KEYFRAMES};
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            if (result.size() >= MAX_ANIMATIONS) throw new ModelFormatException("too many animations");
            result.put(entry.getKey(), parse(entry.getKey(), entry.getValue().getAsJsonObject(), keyframeBudget));
        }
        return result;
    }

    static BedrockAnimation parse(String name, JsonObject raw, int[] budget) throws ModelFormatException {
        Loop loop = Loop.ONCE;
        JsonElement rawLoop = raw.get("loop");
        if (rawLoop != null && rawLoop.isJsonPrimitive()) {
            JsonPrimitive primitive = rawLoop.getAsJsonPrimitive();
            if (primitive.isBoolean()) loop = primitive.getAsBoolean() ? Loop.LOOP : Loop.ONCE;
            else if ("hold_on_last_frame".equals(primitive.getAsString())) loop = Loop.HOLD;
            else if ("true".equals(primitive.getAsString())) loop = Loop.LOOP;
        }
        Map<String, BoneTimeline> bones = new LinkedHashMap<>();
        double maxTime = 0;
        JsonObject rawBones = BedrockGeometry.object(raw, "bones");
        if (rawBones != null) {
            for (Map.Entry<String, JsonElement> entry : rawBones.entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                JsonObject bone = entry.getValue().getAsJsonObject();
                Channel rotation = channel(bone.get("rotation"), false, budget);
                Channel position = channel(bone.get("position"), false, budget);
                Channel scale = channel(bone.get("scale"), true, budget);
                for (Channel channel : List.of(rotation, position, scale)) {
                    if (!channel.keyframes.isEmpty()) {
                        maxTime = Math.max(maxTime, channel.keyframes.get(channel.keyframes.size() - 1).time);
                    }
                }
                bones.put(entry.getKey().toLowerCase(Locale.ROOT), new BoneTimeline(rotation, position, scale));
            }
        }
        double length = raw.has("animation_length") ? BedrockGeometry.number(raw, "animation_length", (float) maxTime) : maxTime;
        if (!Double.isFinite(length) || length < 0) length = maxTime;
        Molang.Expr animTime = raw.has("anim_time_update") ? expression(raw.get("anim_time_update")) : null;
        Molang.Expr blend = raw.has("blend_weight") ? expression(raw.get("blend_weight")) : null;
        return new BedrockAnimation(name, loop, length, bones, animTime, blend);
    }

    private static final Channel EMPTY = new Channel(null, List.of());

    static Channel channel(JsonElement raw, boolean uniformScalar, int[] budget) throws ModelFormatException {
        if (raw == null || raw.isJsonNull()) return EMPTY;
        if (raw.isJsonObject()) {
            JsonObject object = raw.getAsJsonObject();
            if (object.has("vector")) return new Channel(vector(object.get("vector"), uniformScalar), List.of());
            List<Keyframe> keyframes = new ArrayList<>();
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                double time;
                try {
                    time = Double.parseDouble(entry.getKey().trim());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (!Double.isFinite(time) || time < 0) continue;
                if (--budget[0] < 0) throw new ModelFormatException("animations have too many keyframes");
                keyframes.add(keyframe(time, entry.getValue(), uniformScalar));
            }
            keyframes.sort(Comparator.comparingDouble(Keyframe::time));
            return new Channel(null, List.copyOf(keyframes));
        }
        return new Channel(vector(raw, uniformScalar), List.of());
    }

    private static Keyframe keyframe(double time, JsonElement raw, boolean uniformScalar) {
        if (raw.isJsonObject()) {
            JsonObject object = raw.getAsJsonObject();
            Lerp lerp = Lerp.LINEAR;
            String mode = BedrockGeometry.string(object, "lerp_mode", "linear").toLowerCase(Locale.ROOT);
            if (mode.equals("catmullrom")) lerp = Lerp.CATMULLROM;
            else if (mode.equals("step")) lerp = Lerp.STEP;
            if (object.has("vector")) {
                Molang.Expr[] value = vector(object.get("vector"), uniformScalar);
                return new Keyframe(time, value, value, lerp);
            }
            Molang.Expr[] post = object.has("post") ? vector(unwrapVector(object.get("post")), uniformScalar) : null;
            Molang.Expr[] pre = object.has("pre") ? vector(unwrapVector(object.get("pre")), uniformScalar) : null;
            if (pre == null && post == null) pre = post = zero(uniformScalar);
            if (pre == null) pre = post;
            if (post == null) post = pre;
            return new Keyframe(time, pre, post, lerp);
        }
        Molang.Expr[] value = vector(raw, uniformScalar);
        return new Keyframe(time, value, value, Lerp.LINEAR);
    }

    private static JsonElement unwrapVector(JsonElement raw) {
        if (raw.isJsonObject() && raw.getAsJsonObject().has("vector")) return raw.getAsJsonObject().get("vector");
        return raw;
    }

    private static Molang.Expr[] zero(boolean uniformScalar) {
        Molang.Expr value = uniformScalar ? Molang.constant(1) : Molang.ZERO;
        return new Molang.Expr[] {value, value, value};
    }

    static Molang.Expr[] vector(JsonElement raw, boolean uniformScalar) {
        if (raw.isJsonArray()) {
            JsonArray array = raw.getAsJsonArray();
            if (array.size() == 1) {
                Molang.Expr single = expression(array.get(0));
                return new Molang.Expr[] {single, single, single};
            }
            Molang.Expr[] result = new Molang.Expr[3];
            for (int i = 0; i < 3; i++) result[i] = i < array.size() ? expression(array.get(i)) : Molang.ZERO;
            return result;
        }
        Molang.Expr single = expression(raw);
        return new Molang.Expr[] {single, single, single};
    }

    static Molang.Expr expression(JsonElement raw) {
        if (raw == null || !raw.isJsonPrimitive()) return Molang.ZERO;
        JsonPrimitive primitive = raw.getAsJsonPrimitive();
        if (primitive.isNumber()) return Molang.constant(primitive.getAsDouble());
        if (primitive.isBoolean()) return Molang.constant(primitive.getAsBoolean() ? 1 : 0);
        return Molang.parseOrZero(primitive.getAsString());
    }
}
