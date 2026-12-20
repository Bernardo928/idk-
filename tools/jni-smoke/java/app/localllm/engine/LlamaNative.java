package app.localllm.engine;
public class LlamaNative {
    public native String nativeInit(String dir, boolean safe);
    public native int nativeLoad(String path, int nCtx, int nThreads, float temp, boolean lite);
    public native int nativeSetSystemPrompt(String p);
    public native int nativeStartTurn(String p, int n);
    public native String nativeNextToken();
    public native void nativeEndTurn();
    public native int nativeAppendHistory(String role, String content);
    public native void nativeResetChat();
    public native void nativeUnload();
    public native String nativeSystemInfo();
    public native double[] nativeBench(int pp, int tg, int reps);

    public static void main(String[] a) {
        System.load(a[0]);
        LlamaNative n = new LlamaNative();
        System.out.println("init=" + n.nativeInit(a[1], false));
        for (boolean lite : new boolean[]{false, true}) {
            int rc = n.nativeLoad(a[2], 256, 2, 0.7f, lite);
            System.out.println("lite=" + lite + " load=" + rc);
            if (rc != 0) System.exit(1);
            System.out.println("system=" + n.nativeSetSystemPrompt("Você é útil."));
            for (int turn = 0; turn < 6; turn++) {
                System.out.println("start=" + n.nativeStartTurn("Olá, turno " + turn + " " + "x ".repeat(60), 40));
                StringBuilder sb = new StringBuilder(); int k = 0; String t;
                while ((t = n.nativeNextToken()) != null) { sb.append(t); k++; }
                n.nativeEndTurn();
                System.out.println("turn " + turn + ": " + k + " pieces");
            }
            n.nativeResetChat();
            System.out.println("history=" + n.nativeAppendHistory("user", "oi") + "," + n.nativeAppendHistory("assistant", "olá"));
            double[] b = n.nativeBench(300, 8, 2);
            if (b == null || b.length != 6 || !(b[0] > 0) || !(b[2] > 0) || !(b[4] > 0) || !(b[5] > 0)) { System.out.println("bench failed"); System.exit(1); }
            System.out.printf("bench pp=%.1f±%.1f tg=%.1f±%.1f size=%.0f params=%.0f%n", b[0], b[1], b[2], b[3], b[4], b[5]);
            System.out.println("after bench start=" + n.nativeStartTurn("oi", 4)); while (n.nativeNextToken() != null) {} n.nativeEndTurn();
            n.nativeUnload();
        }
        System.out.println("SMOKE OK");
    }
}
