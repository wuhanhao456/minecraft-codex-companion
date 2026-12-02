package io.github.wuhanhao456.wayfellow.forge.client.model;

import io.github.wuhanhao456.wayfellow.forge.model.BedrockAnimation;
import io.github.wuhanhao456.wayfellow.forge.model.Molang;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Picks and plays animations for one companion. Animation names follow Yes Steve Model's player
 * animations ({@code idle}, {@code walk}, {@code run}, {@code jump}, {@code swim}, {@code sleep},
 * {@code swing_hand}, {@code parallel0}...), so YSM models animate without changes and plain
 * Bedrock models can opt in by naming their animations the same way.
 */
public final class CompanionAnimator implements Molang.Scope {
    private static final double CROSSFADE_SECONDS = 0.15;
    private static final String[] PRE_PARALLEL = {
        "pre_parallel0", "pre_parallel1", "pre_parallel2", "pre_parallel3",
        "pre_parallel4", "pre_parallel5", "pre_parallel6", "pre_parallel7",
    };
    private static final String[] PARALLEL = {
        "parallel0", "parallel1", "parallel2", "parallel3", "parallel4", "parallel5", "parallel6", "parallel7",
    };

    /** What the renderer knows about the companion this frame. */
    public static final class State {
        public double seconds;
        public double lifeTime;
        public double gameTime;
        public double groundSpeed;
        public double verticalSpeed;
        public double yawSpeed;
        public double limbSwing;
        public double limbSwingAmount;
        public double headYaw;
        public double headPitch;
        public double bodyYaw;
        public double health;
        public double maxHealth;
        public double hurtTime;
        public double foodLevel;
        public boolean onGround;
        public boolean inWater;
        public boolean swimming;
        public boolean sleeping;
        public boolean riding;
        public boolean crouching;
        public boolean sprinting;
        public boolean fallFlying;
        public boolean climbing;
        public boolean dead;
        public boolean usingItem;
        public boolean usingOffhand;
        public int swingSequence;
        public boolean swingOffhand;
        public boolean hasMainhand;
        public boolean hasOffhand;
        public double armor;
    }

    private record Playing(BedrockAnimation animation, double start) {
    }

    private final BakedCompanionModel model;
    private final Map<String, Double> variables = new HashMap<>();
    private final List<Playing> overlays = new ArrayList<>();
    private Playing main;
    private Playing previousMain;
    private double previousMainEnd;
    private int lastSwingSequence = Integer.MIN_VALUE;
    private boolean lastHurt;
    private State state = new State();
    private double animTime;
    private double lastSeconds = -1;
    private final double[] sample = new double[3];

    /** Per bone: rotation xyz (radians, render space), position xyz (blocks), scale xyz. */
    final float[] pose;

    public CompanionAnimator(BakedCompanionModel model) {
        this.model = model;
        this.pose = new float[model.bones.length * 9];
    }

    public BakedCompanionModel model() {
        return model;
    }

    /** Computes {@link #pose} for this frame. */
    public void update(State current) {
        this.state = current;
        double now = current.seconds;
        double delta = lastSeconds < 0 ? 0 : Math.max(0, Math.min(1, now - lastSeconds));
        lastSeconds = now;
        variables.put("temp.delta_time", delta);
        resetPose();
        if (model.animations.isEmpty()) {
            proceduralPose(current);
            return;
        }
        selectAnimations(current, now);
        for (String name : PRE_PARALLEL) apply(find(name), 0, now, 1);
        if (previousMain != null) {
            double fade = (now - previousMainEnd) / CROSSFADE_SECONDS;
            if (fade >= 1) {
                previousMain = null;
            } else {
                apply(previousMain.animation, previousMain.start, now, 1 - fade);
                if (main != null) apply(main.animation, main.start, now, fade);
            }
        }
        if (previousMain == null && main != null) apply(main.animation, main.start, now, 1);
        // Models without an animation for this state (or without idle) still look around and walk.
        if (main == null) proceduralPose(current);
        Iterator<Playing> iterator = overlays.iterator();
        while (iterator.hasNext()) {
            Playing overlay = iterator.next();
            BedrockAnimation animation = overlay.animation;
            if (animation.loop() == BedrockAnimation.Loop.ONCE && now - overlay.start > Math.max(animation.length(), 0.05)) {
                iterator.remove();
                continue;
            }
            apply(animation, overlay.start, now, 1);
        }
        for (String name : PARALLEL) apply(find(name), 0, now, 1);
    }

    private void resetPose() {
        for (int i = 0; i < model.bones.length; i++) {
            int base = i * 9;
            BakedCompanionModel.Bone bone = model.bones[i];
            pose[base] = bone.restX;
            pose[base + 1] = bone.restY;
            pose[base + 2] = bone.restZ;
            pose[base + 3] = pose[base + 4] = pose[base + 5] = 0;
            pose[base + 6] = pose[base + 7] = pose[base + 8] = 1;
        }
    }

    private void selectAnimations(State s, double now) {
        boolean moving = s.groundSpeed > 0.3;
        String[] wanted;
        if (s.dead) wanted = new String[] {"death", "sleep"};
        else if (s.sleeping) wanted = new String[] {"sleep"};
        else if (s.riding) wanted = new String[] {"ride", "sit"};
        else if (s.fallFlying) wanted = new String[] {"elytra_fly", "fly"};
        else if (s.swimming || (s.inWater && !s.onGround)) wanted = moving ? new String[] {"swim"} : new String[] {"swim_stand", "swim"};
        else if (s.climbing && !s.onGround) wanted = new String[] {"climbing", "climb", "ladder_up"};
        else if (!s.onGround) wanted = new String[] {"jump"};
        else if (s.crouching) wanted = moving ? new String[] {"sneaking", "sneak"} : new String[] {"sneak", "sneaking"};
        else if (s.sprinting || s.groundSpeed > 5.0) wanted = new String[] {"run", "walk"};
        else if (moving) wanted = new String[] {"walk"};
        else wanted = new String[] {"idle"};
        BedrockAnimation next = null;
        for (String name : wanted) {
            next = find(name);
            if (next != null) break;
        }
        if (next == null) next = find("idle");
        if (main == null || main.animation != next) {
            if (main != null && next != null) {
                previousMain = main;
                previousMainEnd = now;
            }
            main = next == null ? null : new Playing(next, now);
        }
        if (s.swingSequence != lastSwingSequence) {
            if (lastSwingSequence != Integer.MIN_VALUE) {
                startOverlay(s.swingOffhand ? find("swing_offhand") : find("swing_hand"), now);
            }
            lastSwingSequence = s.swingSequence;
        }
        boolean hurt = s.hurtTime > 0;
        if (hurt && !lastHurt) startOverlay(find("attacked"), now);
        lastHurt = hurt;
        BedrockAnimation use = s.usingItem ? find(s.usingOffhand ? "use_offhand" : "use_mainhand") : null;
        overlays.removeIf(o -> (o.animation.name().equalsIgnoreCase("use_mainhand")
            || o.animation.name().equalsIgnoreCase("use_offhand")) && o.animation != use);
        if (use != null && overlays.stream().noneMatch(o -> o.animation == use)) overlays.add(new Playing(use, now));
    }

    private void startOverlay(BedrockAnimation animation, double now) {
        if (animation == null) return;
        overlays.removeIf(o -> o.animation == animation);
        if (overlays.size() < 8) overlays.add(new Playing(animation, now));
    }

    private BedrockAnimation find(String name) {
        return model.animations.get(name);
    }

    private void apply(BedrockAnimation animation, double start, double now, double weight) {
        if (animation == null || weight <= 0) return;
        double time = now - start;
        double length = animation.length();
        if (length > 0) {
            if (animation.loop() == BedrockAnimation.Loop.LOOP) time = time % length;
            else time = Math.min(time, length);
        }
        animTime = time;
        if (animation.animTimeUpdate() != null) animTime = animation.animTimeUpdate().eval(this);
        double blend = animation.blendWeight() == null ? 1 : animation.blendWeight().eval(this);
        double w = weight * blend;
        if (w == 0) return;
        for (Map.Entry<String, BedrockAnimation.BoneTimeline> entry : animation.bones().entrySet()) {
            int index = model.bone(entry.getKey());
            if (index < 0) continue;
            BedrockAnimation.BoneTimeline timeline = entry.getValue();
            int base = index * 9;
            if (!timeline.rotation().isEmpty()) {
                timeline.rotation().sample(animTime, this, sample);
                pose[base] += (float) Math.toRadians(-sample[0] * w);
                pose[base + 1] += (float) Math.toRadians(-sample[1] * w);
                pose[base + 2] += (float) Math.toRadians(sample[2] * w);
            }
            if (!timeline.position().isEmpty()) {
                timeline.position().sample(animTime, this, sample);
                pose[base + 3] += (float) (-sample[0] * w / 16.0);
                pose[base + 4] += (float) (sample[1] * w / 16.0);
                pose[base + 5] += (float) (sample[2] * w / 16.0);
            }
            if (!timeline.scale().isEmpty()) {
                timeline.scale().sample(animTime, this, sample);
                pose[base + 6] *= (float) (1 + (sample[0] - 1) * w);
                pose[base + 7] *= (float) (1 + (sample[1] - 1) * w);
                pose[base + 8] *= (float) (1 + (sample[2] - 1) * w);
            }
        }
    }

    /** Head look and limb swing for plain Bedrock models without animations. */
    private void proceduralPose(State s) {
        addRotation(model.firstBone("head"), s.headPitch, s.headYaw);
        double swing = s.limbSwing * 0.6662;
        double amount = Math.min(1, s.limbSwingAmount);
        double arm = Math.toDegrees(Math.cos(swing + Math.PI) * amount);
        double leg = Math.toDegrees(Math.cos(swing) * 1.4 * amount);
        addRotation(model.firstBone("rightarm", "right_arm", "armright"), arm, 0);
        addRotation(model.firstBone("leftarm", "left_arm", "armleft"), -arm, 0);
        addRotation(model.firstBone("rightleg", "right_leg", "legright"), leg, 0);
        addRotation(model.firstBone("leftleg", "left_leg", "legleft"), -leg, 0);
    }

    private void addRotation(int bone, double pitchDegrees, double yawDegrees) {
        if (bone < 0) return;
        pose[bone * 9] += (float) Math.toRadians(-pitchDegrees);
        pose[bone * 9 + 1] += (float) Math.toRadians(-yawDegrees);
    }

    // ---------------------------------------------------------------- Molang scope

    @Override
    public double query(String name, double[] args) {
        State s = state;
        return switch (name) {
            case "query.anim_time" -> animTime;
            case "query.life_time" -> s.lifeTime;
            case "query.time_stamp", "query.time_of_day" -> s.gameTime;
            case "query.delta_time" -> variables.getOrDefault("temp.delta_time", 0.0);
            case "query.ground_speed" -> s.groundSpeed;
            case "query.modified_move_speed" -> s.limbSwingAmount;
            case "query.vertical_speed" -> s.verticalSpeed;
            case "query.yaw_speed" -> s.yawSpeed;
            case "query.modified_distance_moved", "query.walk_distance" -> s.limbSwing;
            case "query.is_on_ground", "ysm.on_ground" -> flag(s.onGround);
            case "query.is_in_water", "query.is_in_water_or_rain", "ysm.is_in_water" -> flag(s.inWater);
            case "query.is_swimming", "ysm.is_swimming" -> flag(s.swimming);
            case "query.is_sneaking", "ysm.is_sneaking" -> flag(s.crouching);
            case "query.is_sprinting", "ysm.is_sprinting" -> flag(s.sprinting);
            case "query.is_sleeping", "ysm.is_sleep" -> flag(s.sleeping);
            case "query.is_riding", "ysm.is_passenger", "ysm.is_riding" -> flag(s.riding);
            case "query.is_gliding", "ysm.elytra_fly" -> flag(s.fallFlying);
            case "query.is_moving" -> flag(s.groundSpeed > 0.3);
            case "query.is_using_item", "ysm.is_using_item" -> flag(s.usingItem);
            case "query.is_alive" -> flag(!s.dead);
            case "query.health", "ysm.health" -> s.health;
            case "query.max_health", "ysm.max_health" -> s.maxHealth;
            case "query.hurt_time", "ysm.hurt_time" -> s.hurtTime;
            case "query.head_x_rotation", "query.target_x_rotation", "ysm.head_pitch" -> s.headPitch;
            case "query.head_y_rotation", "query.target_y_rotation", "ysm.head_yaw" -> s.headYaw;
            case "query.body_y_rotation" -> s.bodyYaw;
            case "ysm.food_level" -> s.foodLevel;
            case "ysm.has_mainhand" -> flag(s.hasMainhand);
            case "ysm.has_offhand" -> flag(s.hasOffhand);
            case "ysm.armor_value" -> s.armor;
            default -> 0;
        };
    }

    private static double flag(boolean value) {
        return value ? 1 : 0;
    }

    @Override
    public double variable(String name) {
        Double value = variables.get(name);
        return value == null ? 0 : value;
    }

    @Override
    public void setVariable(String name, double value) {
        if (variables.size() < 512 || variables.containsKey(name)) variables.put(name, value);
    }
}
