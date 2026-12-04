package com.misanthropy.gc_timing.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PoseStack.Pose.class)
public interface PoseAccessor {
    @Accessor("trustedNormals")
    boolean gct$trustedNormals();

    @Accessor("trustedNormals")
    void gct$setTrustedNormals(boolean trusted);
}
