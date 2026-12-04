package io.github.wuhanhao456.wayfellow.forge;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

final class OwnerDamagePolicy {
    private OwnerDamagePolicy() {
    }

    static boolean isOwnerDamage(
        @Nullable UUID ownerUuid,
        @Nullable UUID directEntityUuid,
        @Nullable UUID causingEntityUuid
    ) {
        return ownerUuid != null
            && (ownerUuid.equals(directEntityUuid) || ownerUuid.equals(causingEntityUuid));
    }
}
