package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.PerfAccelConfig;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

public final class ParallelFeatureAccelTest {
    private ParallelFeatureAccelTest() {}

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void stress() throws Exception {
        int radius = 2;
        record Point(int x, int z) {}
        var active = new HashSet<Point>();
        var completed = new AtomicInteger();
        var random = new Random(1977);
        var futures = new ArrayList<CompletableFuture<Integer>>();
        try (var pool = Executors.newFixedThreadPool(16)) {
            var lock = new FeatureAccelRuntime.RegionLock(pool);
            for (int i = 0; i < 600; i++) {
                var p = new Point(random.nextInt(25) - 12, random.nextInt(25) - 12);
                futures.add(lock.submit(p.x(), p.z(), () -> {
                    synchronized (active) {
                        for (var q : active)
                            check(Math.max(Math.abs(p.x() - q.x()), Math.abs(p.z() - q.z()))
                                    > 2 * radius, "overlap " + p + q);
                        active.add(p);
                    }
                    LockSupport.parkNanos(300_000);
                    synchronized (active) {
                        check(active.remove(p), "missing active task");
                    }
                    return completed.incrementAndGet();
                }));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture<?>[]::new)).get(20, TimeUnit.SECONDS);
            check(completed.get() == 600 && active.isEmpty(), "unfinished work");
        }

        var queue = new ArrayDeque<Runnable>();
        var lock = new FeatureAccelRuntime.RegionLock(queue::add);
        var failure = lock.submit(0, 0, () -> { throw new AssertionError("worker"); });
        var next = lock.submit(2 * radius, -2 * radius, () -> 42);
        var far = lock.submit(-2 * radius - 1, 0, () -> 1);
        check(queue.size() == 2 && !next.isDone(), "only disjoint tasks dispatch");
        queue.removeLast().run();
        check(far.join() == 1 && queue.size() == 1, "disjoint progress");
        queue.remove().run();
        check(failure.isCompletedExceptionally() && queue.size() == 1, "release on Error");
        queue.remove().run();
        check(next.join() == 42, "waiter completion");
        var runs = new AtomicInteger();
        var cancelled = lock.submit(0, 0, runs::incrementAndGet);
        var waiting = lock.submit(0, 0, runs::incrementAndGet);
        waiting.cancel(false);
        cancelled.cancel(false);
        var after = lock.submit(0, 0, () -> 2);
        check(queue.size() == 1, "cancellation released live cells");
        queue.remove().run();
        queue.remove().run();
        check(after.isDone() && after.join() == 2 && runs.get() == 0 && !lock.hasActiveOrWaiting(), "release after cancellation");
        var rejecting = new FeatureAccelRuntime.RegionLock(task -> {
            throw new RejectedExecutionException();
        });
        for (int i = 0; i < 2; i++)
            check(rejecting.submit(0, 0, () -> 1).isCompletedExceptionally(), "rejection leaked cells");
    }

    private static void fairness() {
        var queue = new ArrayDeque<Runnable>();
        var lock = new FeatureAccelRuntime.RegionLock(queue::add);
        lock.submit(-4, 0, () -> 1);
        var older = lock.submit(0, 0, () -> 2);
        var newer = lock.submit(4, 0, () -> 3);
        lock.submit(10, 0, () -> 4);
        check(queue.size() == 2, "new submission jumped older waiter");
        queue.removeLast().run();
        check(queue.size() == 1, "release jumped older waiter");
        queue.remove().run();
        queue.remove().run();
        check(older.isDone() && !newer.isDone(), "FIFO overlap");
        queue.remove().run();
        check(newer.isDone() && lock.awaitIdle(1), "queue drained");
    }

    private static void shutdown() throws Exception {
        var started = new CountDownLatch(1);
        var finish = new CompletableFuture<Integer>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var lock = new FeatureAccelRuntime.RegionLock(pool);
            var active = lock.submit(0, 0, () -> {
                started.countDown();
                return finish.join();
            });
            try {
                check(started.await(5, TimeUnit.SECONDS), "worker start");
                var queued = lock.submit(1, 1, () -> 2);
                check(!lock.awaitIdle(1), "serial fallback entered a busy region");
                var closing = pool.submit(() -> lock.closeAndDrain());
                queued.handle((value, error) -> error).get(5, TimeUnit.SECONDS);
                check(queued.isCancelled() && !closing.isDone(), "shutdown must drain active work");
                check(lock.submit(10, 10, () -> 3).isCancelled(), "closed lock accepted work");
                finish.complete(1);
                check(Boolean.TRUE.equals(closing.get(5, TimeUnit.SECONDS)), "shutdown drain result");
                check(active.get(5, TimeUnit.SECONDS) == 1 && !lock.hasActiveOrWaiting(), "shutdown drain");
            } finally {
                finish.complete(1);
            }
        }

        var dropped = new FeatureAccelRuntime.RegionLock(task -> {});
        var hung = dropped.submit(0, 0, () -> 1);
        var queuedHung = dropped.submit(1, 1, () -> 2);
        check(!dropped.closeAndDrain(TimeUnit.MILLISECONDS.toNanos(50)), "bounded closeAndDrain must time out");
        check(queuedHung.isCancelled() && !hung.isDone(), "bounded closeAndDrain cancelled waiters");
        check(dropped.submit(10, 10, () -> 3).isCancelled(), "timed-out closed lock accepted work");
    }

    private static void singleWorkerForkJoinDrain() throws Exception {
        try (var pool = new ForkJoinPool(1)) {
            var lock = new FeatureAccelRuntime.RegionLock(pool);
            var result = pool.submit(() -> {
                var runs = new AtomicInteger();
                var queued = lock.submit(0, 0, () -> {
                    runs.incrementAndGet();
                    return 7;
                });
                check(lock.awaitIdle(TimeUnit.SECONDS.toNanos(5)), "1-worker FJP drain must compensate");
                check(runs.get() == 1 && !lock.hasActiveOrWaiting(), "1-worker FJP region drained");
                return queued;
            }).get(5, TimeUnit.SECONDS);
            // RegionLock releases cells before publishing the result. Wait outside the
            // pool so waiting on the future cannot provide the compensation under test.
            check(result.get(5, TimeUnit.SECONDS) == 7, "1-worker FJP task completed");
        }
    }

    public static void main(String[] args) throws Exception {
        for (String token : List.of("all", "features", "FEATURE_PARALLEL")) {
            check(!FeatureAccelState.allowsParallel(FeatureAccelState.parseDisableSet("other, " + token)), token);
        }
        check(FeatureAccelState.allowsParallel(FeatureAccelState.parseDisableSet("feature_ore_fast")), "independent gate");
        FeatureAccelState.featureAccel = true;
        check(!FeatureAccelState.isParallelFeaturesEnabled(), "ordinary acceleration opted in");
        FeatureAccelState.parallelFeatures = true;
        try {
            for (String profile : List.of("vanilla_parity", "off")) {
                PerfAccelConfig.applyConfig("vessel.profile", profile);
                check(!FeatureAccelState.isParallelFeaturesEnabled(), profile);
            }
        } finally {
            PerfAccelConfig.resetFromSystemProperties();
        }
        check(FeatureAccelRuntime.canDispatch(HostAbi.HOOK_CHUNK_GEN, false), "ordinary generation");
        check(!FeatureAccelRuntime.canDispatch(HostAbi.HOOK_CHUNK_DECORATE, false), "decorate");
        check(!FeatureAccelRuntime.canDispatch(0, true), "custom feature");
        check(!FeatureAccelRuntime.canDispatch(HostAbi.HOOK_CHUNK_GEN, false, true), "debug feature count");
        FeatureAccelState.parallelFeatures = false;
        check(!FeatureAccelRuntime.canDispatch(0, false), "dynamic disable");
        stress();
        fairness();
        shutdown();
        singleWorkerForkJoinDrain();
        System.out.println("[ParallelFeatureAccelTest] PASS");
    }
}
