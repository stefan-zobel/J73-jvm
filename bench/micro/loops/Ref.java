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
        int nn = argn(a, 3000);
        long sum = 0;
        for (int i = 0; i < nn; i++) {
            for (int j = 0; j < nn; j++) {
                sum += ((long) i * j + j) % 7;
            }
        }
        System.out.println(sum);
    }
}
