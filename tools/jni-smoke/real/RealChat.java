import app.localllm.engine.LlamaNative;
import java.nio.file.*;

/**
 * Drives a real GGUF through the JNI bridge like the app does, on a thread with a given stack
 * size, and prints time, tokens and memory per phase. Used to compare engine changes.
 * Args: lib.so backendsDir model.gguf stackBytes [lite] [maxTokens]
 */
public class RealChat {
    static String mem() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String l : Files.readAllLines(Path.of("/proc/self/status")))
            if (l.startsWith("VmHWM") || l.startsWith("RssAnon") || l.startsWith("RssFile"))
                sb.append(l.split(":")[0]).append('=').append(Long.parseLong(l.replaceAll("\\D", "")) / 1024).append("MB ");
        return sb.toString();
    }

    public static void main(String[] a) throws Exception {
        System.load(a[0]);
        long stack = Long.parseLong(a[3]);
        boolean lite = a.length > 4 && a[4].equals("lite");
        int max = a.length > 5 ? Integer.parseInt(a[5]) : 120;
        Thread t = new Thread(null, () -> {
            try {
                LlamaNative n = new LlamaNative();
                n.nativeInit(a[1], false);
                long t0 = System.nanoTime();
                int rc = n.nativeLoad(a[2], lite ? 1024 : 4096, 4, 0.7f, lite);
                System.out.printf("load=%d %d ms %s%n", rc, (System.nanoTime() - t0) / 1_000_000, mem());
                if (rc != 0) return;
                System.out.println("system=" + n.nativeSetSystemPrompt("Você é um assistente útil. Responda em português do Brasil."));
                String[] msgs = {"Olá! Tudo bem?", "Me manda 3 emojis de animais 🐶 e explica cada um."};
                for (String m : msgs) {
                    t0 = System.nanoTime();
                    int st = n.nativeStartTurn(m, max);
                    long read = (System.nanoTime() - t0) / 1_000_000;
                    StringBuilder sb = new StringBuilder(); String p; int k = 0;
                    t0 = System.nanoTime();
                    while ((p = n.nativeNextToken()) != null) { sb.append(p); k++; }
                    long gen = (System.nanoTime() - t0) / 1_000_000;
                    n.nativeEndTurn();
                    System.out.printf("start=%d read=%d ms gen=%d tokens %d ms (%.1f t/s) %s%n", st, read, k, gen, k * 1000.0 / Math.max(1, gen), mem());
                    System.out.println("REPLY: " + sb);
                }
                n.nativeUnload();
                System.out.println("DONE " + mem());
            } catch (Exception e) { throw new RuntimeException(e); }
        }, "llama", stack);
        t.start(); t.join();
    }
}
