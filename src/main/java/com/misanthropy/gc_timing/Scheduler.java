package com.misanthropy.gc_timing;

import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

public final class Scheduler {
    public static boolean enabled = true;
    private static int quietTicks;
    private static long lastStart;

    private Scheduler() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            PauseGoal.once();
        }
        boolean quiet = mc.screen != null || !mc.isWindowActive();
        Collector.unfelt = quiet;
        if (mc.screen != null && mc.level == null && mc.getOverlay() == null) {
            if (GcTiming.GROW_HEAP.get()) {
                Grow.once();
            }
            if (GcTiming.PAUSE_GOAL.get() != 0) {
                Remark.once();
            }
        }
        quietTicks = quiet ? quietTicks + 1 : 0;
        if (!enabled || quietTicks < 3 || Collector.busy() || !GcTiming.ENABLED.get()) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastStart < 4_000_000_000L) {
            return;
        }
        if (GcTiming.FLUSH_SURVIVORS.get() && Collector.wantsFlush()) {
            lastStart = now;
            Collector.start(true);
        } else if (Collector.edenFill() >= GcTiming.EDEN_FRACTION.get()) {
            lastStart = now;
            Collector.start(false);
        }
    }
}
