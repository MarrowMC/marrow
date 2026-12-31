/** Times CrashReport.preload() alone in a fresh JVM. */
public final class PreloadTime {
    public static void main(String[] a) {
        net.minecraft.SharedConstants.tryDetectVersion();
        long t = System.nanoTime();
        net.minecraft.CrashReport.preload();
        System.out.println((System.nanoTime() - t) / 1_000_000);
        System.exit(0);
    }
}
