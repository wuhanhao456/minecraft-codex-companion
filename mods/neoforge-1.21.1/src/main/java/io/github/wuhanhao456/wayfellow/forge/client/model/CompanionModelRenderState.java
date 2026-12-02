package io.github.wuhanhao456.wayfellow.forge.client.model;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;

import java.util.Map;
import java.util.WeakHashMap;

/** Per-entity animation state for companions drawn with a custom model. */
final class CompanionModelRenderState {
    private static final Map<WayfellowNpcEntity, CompanionAnimator> ANIMATORS = new WeakHashMap<>();

    private CompanionModelRenderState() {
    }

    static CompanionAnimator animator(WayfellowNpcEntity entity, BakedCompanionModel model) {
        CompanionAnimator animator = ANIMATORS.get(entity);
        if (animator == null || animator.model() != model) {
            animator = new CompanionAnimator(model);
            ANIMATORS.put(entity, animator);
        }
        return animator;
    }

    static void clear() {
        ANIMATORS.clear();
    }
}
