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
        int nn = argn(a, 20000);
        int[] vals = new int[20000];
        long seed = 12345;
        for (int i = 0; i < nn; i++) {
            seed = (seed * 1103515245 + 12345) % 2147483648L;
            vals[i] = (int) (seed % 100000);
        }
        for (int i = 0; i < nn - 1; i++) {
            for (int j = 0; j < nn - 1 - i; j++) {
                if (vals[j] > vals[j + 1]) {
                    int t = vals[j];
                    vals[j] = vals[j + 1];
                    vals[j + 1] = t;
                }
            }
        }
        long check = 0;
        for (int i = 0; i < nn; i++) {
            check = (check * 31 + vals[i]) % 1000000007;
        }
        System.out.println(check);
    }
}
