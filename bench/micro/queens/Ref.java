public final class Ref {
    static int argn(String[] a, int dflt) {
        return a.length >= 1 ? Integer.parseInt(a[0]) : dflt;
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        run(args);
        System.err.printf(java.util.Locale.ROOT, "ref.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
    }

    static boolean[] cols = new boolean[16], d1 = new boolean[32], d2 = new boolean[32];
    static int nn, solutions;

    static void place(int row) {
        if (row == nn) {
            solutions++;
            return;
        }
        for (int c = 0; c < nn; c++) {
            if (!cols[c] && !d1[row + c] && !d2[row - c + nn]) {
                cols[c] = d1[row + c] = d2[row - c + nn] = true;
                place(row + 1);
                cols[c] = d1[row + c] = d2[row - c + nn] = false;
            }
        }
    }

    static void run(String[] a) {
        nn = argn(a, 10);
        place(0);
        System.out.println(solutions);
    }
}
