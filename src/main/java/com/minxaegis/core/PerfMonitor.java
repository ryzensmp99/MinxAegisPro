package com.minxaegis.core;

import org.bukkit.Bukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

public final class PerfMonitor {
    private final LongAdder totalChecks = new LongAdder();
    private final LongAdder totalNanos = new LongAdder();
    private final AtomicLong maxCheckNanos = new AtomicLong(0L);
    private final AtomicLong emaNanos = new AtomicLong(0L);

    private final List<LongSupplier> cacheSizeSuppliers = new ArrayList<>();
    private volatile IntSupplier asyncQueueSupplier = () -> 0;

    public void recordCheck(long startNanos) {
        long elapsed = System.nanoTime() - startNanos;
        if (elapsed < 0L) {
            elapsed = 0L;
        }
        totalChecks.increment();
        totalNanos.add(elapsed);

        long currentMax = maxCheckNanos.get();
        if (elapsed > currentMax) {
            maxCheckNanos.compareAndSet(currentMax, elapsed);
        }

        long prevEma = emaNanos.get();
        long nextEma = prevEma == 0L ? elapsed : (prevEma * 19L + elapsed) / 20L;
        emaNanos.lazySet(nextEma);
    }

    public void registerCacheSizeSupplier(LongSupplier supplier) {
        synchronized (cacheSizeSuppliers) {
            cacheSizeSuppliers.add(supplier);
        }
    }

    public void setAsyncQueueSupplier(IntSupplier supplier) {
        this.asyncQueueSupplier = supplier;
    }

    public double getAvgCheckMs() {
        long ema = emaNanos.get();
        return ema / 1_000_000.0;
    }

    public double getMaxCheckMs() {
        return maxCheckNanos.get() / 1_000_000.0;
    }

    public long getTotalChecks() {
        return totalChecks.sum();
    }

    public long getActiveCacheSize() {
        long sum = 0L;
        synchronized (cacheSizeSuppliers) {
            for (LongSupplier supplier : cacheSizeSuppliers) {
                sum += supplier.getAsLong();
            }
        }
        return sum;
    }

    public int getAsyncQueueSize() {
        return asyncQueueSupplier.getAsInt();
    }

    public double getServerTps() {
        double[] tps = Bukkit.getTPS();
        return tps.length > 0 ? Math.min(20.0, tps[0]) : 20.0;
    }

    public double getMspt() {
        return Bukkit.getAverageTickTime();
    }

    public void resetPeaks() {
        maxCheckNanos.set(0L);
    }
}
