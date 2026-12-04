package com.misanthropy.gc_timing;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.LongByReference;
import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.VMOption;

import java.lang.management.ManagementFactory;

public final class PauseGoal {
    interface K32 extends Library {
        Pointer GetModuleHandleA(String name);

        Pointer GetProcAddress(Pointer module, String name);

        Pointer GetCurrentProcess();

        boolean ReadProcessMemory(Pointer process, Pointer address, Memory buffer, long size, LongByReference read);
    }

    private static final long WINDOW_MILLIS = 15_000L;
    private static final String[] MIXED_NAMES = {"G1MixedGCCountTarget", "G1HeapWastePercent", "G1MixedGCLiveThresholdPercent"};
    private static final long[] MIXED_DEFAULTS = {8L, 5L, 85L};
    private static final long[] MIXED_VALUES = {64L, 10L, 65L};
    private static final double FILL_HIGH = 0.82;
    private static final double FILL_LOW = 0.75;
    private static final double TIGHT_MILLIS = 50.0;
    private static K32 k32;
    private static Pointer jvm;
    private static Pointer self;
    private static Pointer goal;
    private static Pointer youngSizes;
    private static boolean youngSizesClash;
    private static final double YOUNG_SHARE = Runtime.getRuntime().availableProcessors() > 4 ? 0.025 : 0.05;
    private static final Pointer[] MIXED_FLAGS = new Pointer[MIXED_NAMES.length];
    private static boolean tight;
    private static double slice;
    private static double max;
    private static boolean tried;
    private static double wanted;
    private static double current;
    private static long windowStart;
    private static long windowMillis;

    private PauseGoal() {
    }

    static synchronized void once() {
        if (tried) {
            return;
        }
        tried = true;
        int millis = GcTiming.PAUSE_GOAL.get();
        if (millis == 0 || !init()) {
            return;
        }
        wanted = millis;
        windowStart = System.nanoTime();
        windowMillis = 0L;
        set(wanted);
        findMixed();
        setMixed(MIXED_VALUES);
        shrinkYoung();
        GcTiming.LOGGER.info("Pause goal set to {} ms", millis);
    }

    private static void findMixed() {
        for (int i = 0; i < MIXED_NAMES.length; i++) {
            Pointer flag = Remark.flag(MIXED_NAMES[i]);
            if (flag != null && flag.getLong(0L) == MIXED_DEFAULTS[i]) {
                MIXED_FLAGS[i] = flag;
            }
        }
    }

    private static void setMixed(long[] values) {
        for (int i = 0; i < values.length; i++) {
            if (MIXED_FLAGS[i] != null) {
                MIXED_FLAGS[i].setLong(0L, values[i]);
            }
        }
    }

    static void shrinkYoung() {
        if (youngSizes == null || youngSizesClash) {
            return;
        }
        int largest = youngSizes.getInt(4L);
        int smallest = Math.max(8, (int) (largest / 0.6 * (tight ? 0.05 : YOUNG_SHARE)));
        if (youngSizes.getInt(0L) != smallest && smallest < largest) {
            youngSizes.setInt(0L, smallest);
            GcTiming.LOGGER.info("Smallest young generation set to {} regions", smallest);
        }
    }

    static synchronized void record(long millis, double oldFill) {
        if (wanted == 0.0) {
            return;
        }
        shrinkYoung();
        if (tight ? oldFill < FILL_LOW : oldFill > FILL_HIGH) {
            tight = !tight;
            setMixed(tight ? MIXED_DEFAULTS : MIXED_VALUES);
            set(tight ? Math.max(wanted, TIGHT_MILLIS) : wanted);
            GcTiming.LOGGER.info("Pause goal set to {} ms, {} % of the heap holds old data", Math.round(current), Math.round(oldFill * 100.0));
        }
        if (tight) {
            return;
        }
        windowMillis += millis;
        long elapsed = (System.nanoTime() - windowStart) / 1_000_000L;
        if (elapsed < WINDOW_MILLIS) {
            return;
        }
        double share = (double) windowMillis / elapsed;
        windowStart = System.nanoTime();
        windowMillis = 0L;
        double next = share > 0.05 ? Math.min(200.0, current * 1.5) : share < 0.02 ? Math.max(wanted, current / 1.5) : current;
        if (next != current) {
            set(next);
            GcTiming.LOGGER.info("Pause goal set to {} ms, collections took {} % of the time", Math.round(next), Math.round(share * 100.0));
        }
    }

    static boolean supported() {
        return System.getProperty("os.name", "").toLowerCase().contains("windows") && Native.POINTER_SIZE == 8;
    }

    static boolean init() {
        if (!supported()) {
            return false;
        }
        try {
            HotSpotDiagnosticMXBean flags = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            VMOption pause = flags.getVMOption("MaxGCPauseMillis");
            VMOption interval = flags.getVMOption("GCPauseIntervalMillis");
            if (pause.getOrigin() == VMOption.Origin.VM_CREATION || interval.getOrigin() == VMOption.Origin.VM_CREATION) {
                GcTiming.LOGGER.info("The pause goal is set by the launch arguments ({} ms), left alone", pause.getValue());
                return false;
            }
            max = Long.parseLong(pause.getValue()) / 1000.0;
            slice = Long.parseLong(interval.getValue()) / 1000.0;
            load();
            long regions = Runtime.getRuntime().totalMemory() / Long.parseLong(flags.getVMOption("G1HeapRegionSize").getValue());
            goal = find(regions);
            return goal != null;
        } catch (Throwable e) {
            GcTiming.LOGGER.info("The pause goal of this Java can't be changed", e);
            goal = null;
            return false;
        }
    }

    static synchronized void load() {
        if (k32 == null) {
            k32 = Native.load("kernel32", K32.class);
            jvm = k32.GetModuleHandleA("jvm.dll");
            self = k32.GetCurrentProcess();
        }
    }

    static boolean set(double millis) {
        if (goal == null) {
            return false;
        }
        current = millis;
        goal.setDouble(8L, millis / 1000.0);
        goal.setDouble(0L, (millis + 1.0) / 1000.0);
        return true;
    }

    private static Pointer find(long regions) {
        Pointer p = symbol("gHotSpotVMStructs").getPointer(0L);
        long stride = symbol("gHotSpotVMStructEntryArrayStride").getLong(0L);
        long type = symbol("gHotSpotVMStructEntryTypeNameOffset").getLong(0L);
        long field = symbol("gHotSpotVMStructEntryFieldNameOffset").getLong(0L);
        long address = symbol("gHotSpotVMStructEntryAddressOffset").getLong(0L);
        long heapField = 0L;
        for (int i = 0; i < 20000; i++, p = p.share(stride)) {
            Pointer t = p.getPointer(type);
            if (t == null) {
                break;
            }
            if (t.getString(0L).equals("Universe") && p.getPointer(field).getString(0L).equals("_collectedHeap")) {
                heapField = p.getLong(address);
                break;
            }
        }
        long heapSize = 0L;
        p = symbol("gHotSpotVMTypes").getPointer(0L);
        stride = symbol("gHotSpotVMTypeEntryArrayStride").getLong(0L);
        type = symbol("gHotSpotVMTypeEntryTypeNameOffset").getLong(0L);
        long size = symbol("gHotSpotVMTypeEntrySizeOffset").getLong(0L);
        for (int i = 0; i < 20000; i++, p = p.share(stride)) {
            Pointer t = p.getPointer(type);
            if (t == null) {
                break;
            }
            if (t.getString(0L).equals("G1CollectedHeap")) {
                heapSize = p.getLong(size);
                break;
            }
        }
        if (heapField == 0L || heapSize < 64L || heapSize > 65536L) {
            return null;
        }
        long heap = new Pointer(heapField).getLong(0L);
        Memory object = new Memory(1280L);
        Memory candidate = new Memory(16L);
        long a = Double.doubleToRawLongBits(slice);
        long b = Double.doubleToRawLongBits(max);
        long found = 0L;
        for (long o = 0L; o + 8L <= heapSize; o += 8L) {
            long q = new Pointer(heap + o).getLong(0L);
            if (!plausible(q) || !read(q, object)) {
                continue;
            }
            for (long i = 0L; i + 8L <= 1280L; i += 8L) {
                long c = object.getLong(i);
                if (!plausible(c) || !read(c, candidate) || candidate.getLong(0L) != a || candidate.getLong(8L) != b) {
                    continue;
                }
                if (found != 0L && found != c) {
                    return null;
                }
                found = c;
                findYoung(q, object, regions);
            }
        }
        return found == 0L ? null : new Pointer(found);
    }

    private static void findYoung(long policy, Memory object, long regions) {
        for (long i = 0L; i + 16L <= 1280L; i += 4L) {
            if (object.getInt(i) == 0 && object.getByte(i + 4L) == 1 && object.getInt(i + 8L) == regions * 5L / 100L && object.getInt(i + 12L) == regions * 60L / 100L) {
                Pointer sizes = new Pointer(policy + i + 8L);
                youngSizesClash |= youngSizes != null && !youngSizes.equals(sizes);
                youngSizes = sizes;
            }
        }
    }

    static Pointer symbol(String name) {
        Pointer p = k32.GetProcAddress(jvm, name);
        if (p == null) {
            throw new IllegalStateException(name);
        }
        return p;
    }

    private static boolean plausible(long address) {
        return address > 0x10000L && (address & 7L) == 0L && address >>> 47 == 0L;
    }

    private static boolean read(long address, Memory into) {
        LongByReference n = new LongByReference();
        return k32.ReadProcessMemory(self, new Pointer(address), into, into.size(), n) && n.getValue() == into.size();
    }
}
