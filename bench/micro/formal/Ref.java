public final class Ref {
    static int argn(String[] a, int dflt) {
        return a.length >= 1 ? Integer.parseInt(a[0]) : dflt;
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        run(args);
        System.err.printf(java.util.Locale.ROOT, "ref.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
    }

    interface F {
        long apply(long a);
    }

    static long apply(F f, int x, long y) {
        return (y + f.apply(x)) % 1000000007;
    }

    static void run(String[] a) {
        int nn = argn(a, 5000000);
        F twice = v -> v * 2, plusOne = v -> v + 1;
        long acc = 0;
        for (int i = 1; i <= nn; i++) {
            acc = i % 2 == 0 ? apply(twice, i, acc) : apply(plusOne, i, acc);
        }
        System.out.println(acc);
    }
}
