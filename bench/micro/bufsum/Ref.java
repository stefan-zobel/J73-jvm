public final class Ref {
    static int argn(String[] a, int dflt) {
        return a.length >= 1 ? Integer.parseInt(a[0]) : dflt;
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        run(args);
        System.err.printf(java.util.Locale.ROOT, "ref.timing run %.1f ms%n", (System.nanoTime() - t0) / 1e6);
    }

    static final int NBUF = 256;

    static long checksum(int[] tb) {
        long acc = 0;
        for (int i = 1; i <= NBUF; i++) {
            acc += (long) tb[i] * i;
        }
        return acc;
    }

    static int mix(int vv) {
        return vv * 3 % 1000;
    }

    static void run(String[] a) {
        int rounds = argn(a, 2000);
        int[] buf = new int[NBUF + 1];
        for (int i = 1; i <= NBUF; i++) {
            buf[i] = i * 7 % 1000;
        }
        long sum = 0;
        for (int r = 1; r <= rounds; r++) {
            sum = (sum + checksum(buf)) % 1000000007;
            buf[r % NBUF + 1] = mix(r);
        }
        System.out.println(sum);
    }
}
