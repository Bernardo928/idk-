import app.localllm.engine.LlamaNative;

/** Drives a real GGUF through the JNI bridge like the app does, on a thread with a given stack size. */
public class RealChat {
    public static void main(String[] a) throws Exception {
        System.load(a[0]);
        long stack = Long.parseLong(a[3]);
        Thread t = new Thread(null, () -> {
            LlamaNative n = new LlamaNative();
            n.nativeInit(a[1], false);
            boolean lite = a.length > 4 && a[4].equals("lite");
            int rc = n.nativeLoad(a[2], lite ? 1024 : 4096, 4, 0.7f, lite);
            System.out.println("load=" + rc);
            if (rc != 0) return;
            System.out.println("system=" + n.nativeSetSystemPrompt("Você é um assistente útil. Responda em português do Brasil."));
            String[] msgs = {"Olá! Tudo bem?", "Me manda 3 emojis de animais 🐶 e explica cada um."};
            for (String m : msgs) {
                System.out.println("start=" + n.nativeStartTurn(m, 120));
                StringBuilder sb = new StringBuilder(); String p;
                while ((p = n.nativeNextToken()) != null) sb.append(p);
                n.nativeEndTurn();
                System.out.println("REPLY: " + sb);
            }
            n.nativeUnload();
            System.out.println("DONE");
        }, "llama", stack);
        t.start(); t.join();
    }
}
