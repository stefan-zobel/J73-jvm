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
        int nn = argn(a, 4000000);
        boolean[] flags = new boolean[4000001];
        int count = 0;
        for (int r = 1; r <= 3; r++) {
            for (int i = 2; i <= nn; i++) {
                flags[i] = true;
            }
            count = 0;
            for (int i = 2; i <= nn; i++) {
                if (flags[i]) {
                    count++;
                    for (int k = i + i; k <= nn; k += i) {
                        flags[k] = false;
                    }
                }
            }
        }
        System.out.println(count);
    }
}
