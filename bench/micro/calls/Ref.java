public final class Ref {
    static int argn(String[] a, int dflt) {
        return a.length >= 1 ? Integer.parseInt(a[0]) : dflt;
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        run(args);
        System.err.printf(java.util.Locale.ROOT, "ref.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
    }

    static long sum, mix;

    static void step(int x, long y) {
        sum = (y + x) % 1000000007;
        mix = x * 3L + 1;
    }

    static void run(String[] a) {
        int nn = argn(a, 10000000);
        long ss = 0, pp = 1;
        for (int i = 1; i <= nn; i++) {
            step(i, ss);
            ss = sum;
            pp = (pp + mix) % 1000003;
        }
        System.out.println(ss + " " + pp);
    }
}
