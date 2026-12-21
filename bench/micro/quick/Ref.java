public final class Ref {
    static int argn(String[] a, int dflt) {
        return a.length >= 1 ? Integer.parseInt(a[0]) : dflt;
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        run(args);
        System.err.printf(java.util.Locale.ROOT, "ref.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
    }

    static int[] vals = new int[1000000];

    static void sort(int lo, int hi) {
        if (lo >= hi) {
            return;
        }
        int pivot = vals[(lo + hi) / 2];
        int i = lo, j = hi;
        while (i <= j) {
            while (vals[i] < pivot) {
                i++;
            }
            while (vals[j] > pivot) {
                j--;
            }
            if (i <= j) {
                int t = vals[i];
                vals[i] = vals[j];
                vals[j] = t;
                i++;
                j--;
            }
        }
        sort(lo, j);
        sort(i, hi);
    }

    static void run(String[] a) {
        int nn = argn(a, 1000000);
        long seed = 12345;
        for (int i = 0; i < nn; i++) {
            seed = (seed * 1103515245 + 12345) % 2147483648L;
            vals[i] = (int) (seed % 1000000);
        }
        sort(0, nn - 1);
        long check = 0;
        for (int i = 0; i < nn; i++) {
            check = (check * 31 + vals[i]) % 1000000007;
        }
        System.out.println(check);
    }
}
