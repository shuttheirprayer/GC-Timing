package com.misanthropy.gc_timing;

import com.sun.jna.Pointer;
import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.VMOption;

import java.lang.management.ManagementFactory;

public final class Remark {
    private static final String FLAG = "ClassUnloadingWithConcurrentMark";
    private static final String CONCURRENT = "ExplicitGCInvokesConcurrent";
    private static boolean tried;

    private Remark() {
    }

    static void once() {
        if (tried) {
            return;
        }
        tried = true;
        if (!PauseGoal.supported()) {
            return;
        }
        Thread t = new Thread(Remark::stop, "GC Timing remark");
        t.setDaemon(true);
        t.start();
    }

    private static void stop() {
        try {
            HotSpotDiagnosticMXBean flags = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            VMOption unloading = flags.getVMOption(FLAG);
            if (unloading.getOrigin() != VMOption.Origin.DEFAULT || !Boolean.parseBoolean(unloading.getValue())
                    || Boolean.parseBoolean(flags.getVMOption("DisableExplicitGC").getValue())) {
                return;
            }
            boolean concurrent = Boolean.parseBoolean(flags.getVMOption(CONCURRENT).getValue());
            PauseGoal.load();
            Pointer flag = flag(FLAG);
            Pointer explicit = concurrent ? null : flag(CONCURRENT);
            if (flag == null || flag.getByte(0L) != 1 || !concurrent && (explicit == null || explicit.getByte(0L) != 0)) {
                return;
            }
            long t0 = System.nanoTime();
            if (concurrent) {
                System.gc();
            } else {
                explicit.setByte(0L, (byte) 1);
                try {
                    System.gc();
                } finally {
                    explicit.setByte(0L, (byte) 0);
                }
            }
            long millis = (System.nanoTime() - t0) / 1_000_000L;
            if (millis < 20L) {
                return;
            }
            flag.setByte(0L, (byte) 0);
            GcTiming.LOGGER.info("Classes are no longer unloaded during play, the collection before that took {} ms", millis);
        } catch (Throwable e) {
            GcTiming.LOGGER.info("Class unloading of this Java can't be changed", e);
        }
    }

    static Pointer flag(String wanted) {
        Pointer p = PauseGoal.symbol("gHotSpotVMStructs").getPointer(0L);
        long stride = PauseGoal.symbol("gHotSpotVMStructEntryArrayStride").getLong(0L);
        long type = PauseGoal.symbol("gHotSpotVMStructEntryTypeNameOffset").getLong(0L);
        long field = PauseGoal.symbol("gHotSpotVMStructEntryFieldNameOffset").getLong(0L);
        long offset = PauseGoal.symbol("gHotSpotVMStructEntryOffsetOffset").getLong(0L);
        long address = PauseGoal.symbol("gHotSpotVMStructEntryAddressOffset").getLong(0L);
        Pointer flags = null;
        long count = 0L;
        long name = -1L;
        long value = -1L;
        for (int i = 0; i < 20000; i++, p = p.share(stride)) {
            Pointer t = p.getPointer(type);
            if (t == null) {
                break;
            }
            if (!t.getString(0L).equals("JVMFlag")) {
                continue;
            }
            switch (p.getPointer(field).getString(0L)) {
                case "flags" -> flags = p.getPointer(address).getPointer(0L);
                case "numFlags" -> count = p.getPointer(address).getLong(0L);
                case "_name" -> name = p.getLong(offset);
                case "_addr" -> value = p.getLong(offset);
                default -> {
                }
            }
        }
        long size = 0L;
        p = PauseGoal.symbol("gHotSpotVMTypes").getPointer(0L);
        stride = PauseGoal.symbol("gHotSpotVMTypeEntryArrayStride").getLong(0L);
        type = PauseGoal.symbol("gHotSpotVMTypeEntryTypeNameOffset").getLong(0L);
        long sizeOffset = PauseGoal.symbol("gHotSpotVMTypeEntrySizeOffset").getLong(0L);
        for (int i = 0; i < 20000; i++, p = p.share(stride)) {
            Pointer t = p.getPointer(type);
            if (t == null) {
                break;
            }
            if (t.getString(0L).equals("JVMFlag")) {
                size = p.getLong(sizeOffset);
                break;
            }
        }
        if (flags == null || name < 0L || value < 0L || size <= 0L || size > 256L || count <= 0L || count > 10000L) {
            return null;
        }
        for (long i = 0L; i < count; i++) {
            Pointer f = flags.share(i * size);
            Pointer n = f.getPointer(name);
            if (n != null && n.getString(0L).equals(wanted)) {
                return f.getPointer(value);
            }
        }
        return null;
    }
}
