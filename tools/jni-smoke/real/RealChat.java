import app.localllm.engine.LlamaNative;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Drives a real GGUF through the JNI bridge like the app does (whole conversation on every
 * turn, on a thread with a given stack size) and prints time, tokens and memory per phase.
 * Needs a library built with -DLOCALLLM_TEST (for the context numbers). Used to compare engine changes.
 * Args: lib.so backendsDir model.gguf stackBytes [lite|normal] [maxTokens] [think|nothink] [dump]
 *   dump: print the text the model has in memory after each turn start.
 */
public class RealChat {
    static String mem() throws Exception {
        long rss = 0, hwm = 0, anon = 0, file = 0;
        for (String l : Files.readAllLines(Path.of("/proc/self/status"))) {
            long v = l.replaceAll("\\D", "").isEmpty() ? 0 : Long.parseLong(l.replaceAll("\\D", "")) / 1024;
            if (l.startsWith("VmRSS")) rss = v;
            else if (l.startsWith("VmHWM")) hwm = v;
            else if (l.startsWith("RssAnon")) anon = v;
            else if (l.startsWith("RssFile")) file = v;
        }
        return String.format("RSS=%dMB (anon %d, file %d) peak=%dMB", rss, anon, file, hwm);
    }

    static String dbg(LlamaNative n) {
        String d = n.nativeDebugContext();
        return d == null ? "" : d;
    }

    public static void main(String[] a) throws Exception {
        System.load(a[0]);
        long stack = Long.parseLong(a[3]);
        boolean lite = a.length > 4 && a[4].equals("lite");
        int max = a.length > 5 ? Integer.parseInt(a[5]) : 120;
        boolean think = a.length > 6 && a[6].equals("think");
        boolean dump = a.length > 7 && a[7].equals("dump");
        Thread t = new Thread(null, () -> {
            try {
                LlamaNative n = new LlamaNative();
                n.nativeInit(a[1], false);
                System.out.println("start " + mem());
                long t0 = System.nanoTime();
                int rc = n.nativeLoad(a[2], lite ? 1024 : 4096, 4, lite);
                System.out.printf("load=%d %d ms %s%n", rc, (System.nanoTime() - t0) / 1_000_000, mem());
                if (rc != 0) return;
                List<String> roles = new ArrayList<>(), texts = new ArrayList<>();
                roles.add("system"); texts.add("Você é um assistente útil. Responda em português do Brasil.");
                String[] msgs = {"Olá! Tudo bem?", "Me manda 3 emojis de animais 🐶 e explica cada um.", "Agora troca o segundo por um bicho do mar."};
                for (int turn = 0; turn < msgs.length; turn++) {
                    roles.add("user"); texts.add(msgs[turn]);
                    t0 = System.nanoTime();
                    int st = n.nativeStartTurn(roles.toArray(new String[0]), texts.toArray(new String[0]), "", max, 0.7f, think, 4);
                    long read = (System.nanoTime() - t0) / 1_000_000;
                    String d = dbg(n);
                    System.out.printf("turn %d start=%d read=%d ms [%s]%n", turn + 1, st, read, d.substring(0, Math.max(0, d.indexOf('\n'))));
                    if (dump) System.out.println("CONTEXT: " + d.substring(d.indexOf('\n') + 1));
                    if (st != 0) return;
                    StringBuilder sb = new StringBuilder(); String p; int k = 0;
                    t0 = System.nanoTime();
                    while ((p = n.nativeNextToken()) != null) { sb.append(p); k++; }
                    long gen = (System.nanoTime() - t0) / 1_000_000;
                    System.out.printf("turn %d gen=%d pieces %d ms (%.1f t/s) finish=%d %s%n", turn + 1, k, gen, k * 1000.0 / Math.max(1, gen), n.nativeFinishReason(), mem());
                    System.out.println("REPLY: " + sb);
                    roles.add("assistant"); texts.add(sb.toString());
                }
                // Cancel while a long conversation is being read, from another thread.
                roles.add("user"); texts.add("Resuma tudo isto: " + "um texto bem longo para ler devagar. ".repeat(lite ? 40 : 90));
                final long[] cancelAt = {0};
                Thread c = new Thread(() -> {
                    try { Thread.sleep(700); } catch (InterruptedException e) { return; }
                    cancelAt[0] = System.nanoTime();
                    n.nativeCancel();
                });
                c.start();
                t0 = System.nanoTime();
                int st = n.nativeStartTurn(roles.toArray(new String[0]), texts.toArray(new String[0]), "", max, 0.7f, think, 4);
                long end = System.nanoTime();
                c.join();
                System.out.printf("cancel: start=%d after %d ms in the read, returned %d ms after nativeCancel (progress %d%%)%n",
                        st, (end - t0) / 1_000_000, (end - cancelAt[0]) / 1_000_000, n.nativePromptProgress());
                // The next turn still works and the memory is consistent.
                roles.subList(roles.size() - 1, roles.size()).clear(); texts.subList(texts.size() - 1, texts.size()).clear();
                roles.add("user"); texts.add("Diz só: ok.");
                st = n.nativeStartTurn(roles.toArray(new String[0]), texts.toArray(new String[0]), "", 8, 0.7f, false, 4);
                StringBuilder sb = new StringBuilder(); String p;
                while (st == 0 && (p = n.nativeNextToken()) != null) sb.append(p);
                System.out.println("after cancel: start=" + st + " reply=" + sb);
                n.nativeUnload();
                System.out.println("DONE " + mem());
            } catch (Exception e) { throw new RuntimeException(e); }
        }, "llama", stack);
        t.start(); t.join();
    }
}
