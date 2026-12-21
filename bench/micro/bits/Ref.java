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
        long seed = 7, total = 0;
        for (int i = 1; i <= nn; i++) {
            seed = (seed * 1103515245 + 12345) % 2147483648L;
            long v = seed & 0xFFFFFFFFL;
            while (v != 0) {
                if ((v & 1) != 0) {
                    total++;
                }
                v >>>= 1;
            }
        }
        System.out.println(total);
    }
}
