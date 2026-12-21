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
        int nn = argn(a, 600);
        int inside = 0;
        for (int y = 0; y < nn; y++) {
            for (int x = 0; x < nn; x++) {
                double cr = 3.0 * (double) x / (double) nn - 2.0;
                double ci = 2.5 * (double) y / (double) nn - 1.25;
                double zr = 0.0, zi = 0.0;
                int it = 0;
                while (it < 100 && zr * zr + zi * zi <= 4.0) {
                    double tt = zr * zr - zi * zi + cr;
                    zi = 2.0 * zr * zi + ci;
                    zr = tt;
                    it++;
                }
                if (it == 100) {
                    inside++;
                }
            }
        }
        System.out.println(inside);
    }
}
