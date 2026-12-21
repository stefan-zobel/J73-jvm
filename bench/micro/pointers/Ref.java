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
        int rounds = argn(a, 2000);
        int[] value = new int[1001];
        int[] link = new int[1001];
        int head = 0;
        for (int i = 1; i <= 1000; i++) {
            value[i] = i;
            link[i] = head;
            head = i;
        }
        long sum = 0;
        for (int r = 1; r <= rounds; r++) {
            for (int p = head; p != 0; p = link[p]) {
                sum += value[p];
            }
        }
        System.out.println(sum);
    }
}
