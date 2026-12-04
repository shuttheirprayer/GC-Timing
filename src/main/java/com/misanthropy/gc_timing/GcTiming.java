package com.misanthropy.gc_timing;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(GcTiming.MOD_ID)
public final class GcTiming {
    public static final String MOD_ID = "gc_timing";
    public static final Logger LOGGER = LoggerFactory.getLogger("GC Timing");

    static final ModConfigSpec SPEC;
    static final ModConfigSpec.BooleanValue ENABLED;
    static final ModConfigSpec.BooleanValue FLUSH_SURVIVORS;
    static final ModConfigSpec.DoubleValue EDEN_FRACTION;
    static final ModConfigSpec.BooleanValue LOG;
    static final ModConfigSpec.BooleanValue GROW_HEAP;
    static final ModConfigSpec.IntValue PAUSE_GOAL;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        ENABLED = b.comment("Run young garbage collections while a menu, a loading screen or another window has focus, so fewer pauses land during play.")
                .define("enabled", true);
        FLUSH_SURVIVORS = b.comment("When long-lived world data keeps getting copied by every collection, move it to the old generation during a menu.")
                .define("flushSurvivors", false);
        EDEN_FRACTION = b.comment("How full the young generation must be before a menu collection runs (0.1 to 0.9).")
                .defineInRange("edenFraction", 0.3, 0.1, 0.9);
        LOG = b.comment("Log every collection this mod runs.")
                .define("log", false);
        GROW_HEAP = b.comment("Grow the heap to its full size once on the title screen. Otherwise the JVM does it in one step in the middle of play, the first time the heap fills up, and the whole game freezes for 130 to 310 ms. Skipped when the PC has little free memory.")
                .define("growHeapEarly", true);
        PAUSE_GOAL = b.comment("How long one collection may stop the game, in milliseconds. Java aims for 200 on its own, which lands as freezes of 35 to 80 ms while exploring. 8 gives many more pauses that are a fraction as long. It is raised by itself on PCs where the collections take too much time. Left alone when the launch arguments set it. 0 turns this off. Needs a restart.")
                .defineInRange("pauseGoal", 8, 0, 200);
        SPEC = b.build();
    }

    public GcTiming(ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, SPEC);
        if (FMLEnvironment.dist == Dist.CLIENT && Collector.init()) {
            NeoForge.EVENT_BUS.register(Scheduler.class);
        }
    }
}
