public final class Ref {
    static int argn(String[] a, int dflt) {
        return a.length >= 1 ? Integer.parseInt(a[0]) : dflt;
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        run(args);
        System.err.printf(java.util.Locale.ROOT, "ref.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
    }

    static void run(String[] a) {
        int nn = argn(a, 3000000);
        double acc = 0.0;
        for (int i = 1; i <= nn; i++) {
            double x = (double) i * 0.001;
            acc = acc + Math.sqrt(x) * Math.sin(x) + Math.cos(x) / (1.0 + x);
        }
        System.out.println((long) Math.floor(acc * 1000.0));
    }
}
