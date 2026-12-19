package app.localllm.engine;
public class LlamaNative {
    public native void nativeInit(String dir);
    public native int nativeLoad(String path, int nCtx, int nThreads, float temp, boolean lite);
    public native int nativeSetSystemPrompt(String p);
    public native int nativeStartTurn(String p, int n);
    public native String nativeNextToken();
    public native void nativeEndTurn();
    public native int nativeAppendHistory(String role, String content);
    public native void nativeResetChat();
    public native void nativeUnload();
    public native String nativeSystemInfo();
    public native String nativeBench(int pp, int tg);

    public static void main(String[] a) {
        System.load(a[0]);
        LlamaNative n = new LlamaNative();
        n.nativeInit(a[1]);
        for (boolean lite : new boolean[]{false, true}) {
            int rc = n.nativeLoad(a[2], 256, 2, 0.7f, lite);
            System.out.println("lite=" + lite + " load=" + rc);
            if (rc != 0) System.exit(1);
            System.out.println("system=" + n.nativeSetSystemPrompt("Você é útil."));
            for (int turn = 0; turn < 3; turn++) {
                System.out.println("start=" + n.nativeStartTurn("Olá, turno " + turn + " " + "x ".repeat(60), 40));
                StringBuilder sb = new StringBuilder(); int k = 0; String t;
                while ((t = n.nativeNextToken()) != null) { sb.append(t); k++; }
                n.nativeEndTurn();
                System.out.println("turn " + turn + ": " + k + " pieces");
            }
            n.nativeResetChat();
            System.out.println("history=" + n.nativeAppendHistory("user", "oi") + "," + n.nativeAppendHistory("assistant", "olá"));
            System.out.print(n.nativeBench(64, 8));
            n.nativeUnload();
        }
        System.out.println("SMOKE OK");
    }
}
