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
        int nn = argn(a, 2000000);
        byte[] text = new byte[10];
        int pals = 0;
        for (int i = 1; i <= nn; i++) {
            int v = i, len = 0;
            while (v > 0) {
                text[len] = (byte) (48 + v % 10);
                v = v / 10;
                len++;
            }
            boolean ok = true;
            for (int k = 0; k < len / 2 && ok; k++) {
                if (text[k] != text[len - 1 - k]) {
                    ok = false;
                }
            }
            if (ok) {
                pals++;
            }
        }
        System.out.println(pals);
    }
}
