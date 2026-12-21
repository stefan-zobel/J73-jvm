public final class Ref {
    static int argn(String[] a, int dflt) {
        return a.length >= 1 ? Integer.parseInt(a[0]) : dflt;
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        run(args);
        System.err.printf(java.util.Locale.ROOT, "ref.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
    }

    static long total;

    static void bump(int v) {
        total = (total + (long) v * v) % 1000000007;
    }

    static void run(String[] a) {
        int nn = argn(a, 5000000);
        total = 0;
        for (int i = 1; i <= nn; i++) {
            bump(i);
        }
        System.out.println(total);
    }
}
