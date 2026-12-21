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
        int nn = argn(a, 1000000);
        int best = 0, bestLen = 0;
        for (int i = 1; i < nn; i++) {
            long x = i;
            int len = 1;
            while (x != 1) {
                if (x % 2 == 0) {
                    x = x / 2;
                } else {
                    x = 3 * x + 1;
                }
                len++;
            }
            if (len > bestLen) {
                bestLen = len;
                best = i;
            }
        }
        System.out.println(best + " " + bestLen);
    }
}
