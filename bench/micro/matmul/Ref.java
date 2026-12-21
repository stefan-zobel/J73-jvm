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
        int nn = argn(a, 400);
        double[][] aa = new double[400][400], bb = new double[400][400], cc = new double[400][400];
        for (int i = 0; i < nn; i++) {
            for (int j = 0; j < nn; j++) {
                aa[i][j] = (double) ((i + j) % 10) / 10.0;
                bb[i][j] = (double) ((i * j) % 10) / 10.0;
            }
        }
        for (int r = 1; r <= 3; r++) {
            for (int i = 0; i < nn; i++) {
                for (int j = 0; j < nn; j++) {
                    double ss = 0.0;
                    for (int k = 0; k < nn; k++) {
                        ss = ss + aa[i][k] * bb[k][j];
                    }
                    cc[i][j] = ss;
                }
            }
        }
        double total = 0.0;
        for (int i = 0; i < nn; i++) {
            for (int j = 0; j < nn; j++) {
                total = total + cc[i][j];
            }
        }
        System.out.println((long) Math.floor(total * 1000.0));
    }
}
