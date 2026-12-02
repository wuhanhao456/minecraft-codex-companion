package cn.codex.minecraftbridge.forge.client.model;

import cn.codex.minecraftbridge.forge.CodexNpcEntity;

import java.util.Map;
import java.util.WeakHashMap;

/** Per-entity animation state for companions drawn with a custom model. */
final class CompanionModelRenderState {
    private static final Map<CodexNpcEntity, CompanionAnimator> ANIMATORS = new WeakHashMap<>();

    private CompanionModelRenderState() {
    }

    static CompanionAnimator animator(CodexNpcEntity entity, BakedCompanionModel model) {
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
