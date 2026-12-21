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
        int nn = argn(a, 20000000);
        long acc = 0;
        for (int i = 0; i < nn; i++) {
            switch (i % 8) {
                case 0 -> acc += 1;
                case 1 -> acc += i;
                case 2, 3 -> acc -= 2;
                case 4 -> acc += i % 3;
                case 5, 6 -> acc += 5;
                default -> acc -= 1;
            }
        }
        System.out.println(acc);
    }
}
