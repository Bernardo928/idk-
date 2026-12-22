package app.localllm.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Drives liblocalllm.so like the app does and stops with a non-zero exit code on the first check
 * that fails. Natives mirror app/src/main/java/app/localllm/engine/LlamaNative.kt (plus the
 * test-only nativeDebugContext).
 * Args: lib.so backendsDir tiny.gguf slow.gguf [noshift]
 */
public class LlamaNative {
    public native String nativeInit(String dir, boolean safe);
    public native int nativeLoad(String path, int nCtx, int nThreads, boolean lite);
    public native int nativeStartTurn(String[] roles, String[] contents, String prefill, int nPredict, float temp,
                                      boolean think, int nThreads);
    public native String nativeNextToken();
    public native int nativeFinishReason();
    public native int nativePromptProgress();
    public native void nativeCancel();
    public native void nativeUnload();
    public native String nativeSystemInfo();
    public native double[] nativeBench(int pp, int tg, int reps, int nThreads);
    public native String nativeDebugContext();

    static final int N_CTX = 512;
    static final int TOKENS_PER_WORD = 5; // about, for words()
    static LlamaNative n;
    static boolean noshift;

    static void check(boolean ok, String what) {
        if (ok) return;
        System.out.println("SMOKE FAIL: " + what);
        System.exit(1);
    }

    /** One conversation: {role, content} pairs. */
    static class Chat {
        final List<String[]> msgs = new ArrayList<>();
        Chat add(String role, String text) { msgs.add(new String[]{role, text}); return this; }
        Chat copy() { Chat c = new Chat(); c.msgs.addAll(msgs); return c; }
        String[] roles() { return msgs.stream().map(m -> m[0]).toArray(String[]::new); }
        String[] contents() { return msgs.stream().map(m -> m[1]).toArray(String[]::new); }
        /** The model's template (see mkmodel.py) applied by hand. */
        String render(String prefill) {
            StringBuilder sb = new StringBuilder();
            for (String[] m : msgs) sb.append("<|").append(m[0]).append("|>").append(m[1]).append('\n');
            return sb.append("<|assistant|>").append(prefill).toString();
        }
    }

    /** Result of one turn: start code, reply text, finish reason, numbers from the debug hook. */
    static class Turn {
        int rc, finish, pieces, reused, read, total;
        String reply = "", context = "";
    }

    static int field(String head, String key) {
        for (String kv : head.split(" ")) if (kv.startsWith(key + "=")) return Integer.parseInt(kv.substring(key.length() + 1));
        throw new IllegalStateException(head);
    }

    static void debugInto(Turn t) {
        String d = n.nativeDebugContext();
        int nl = d.indexOf('\n');
        String head = d.substring(0, nl);
        t.reused = field(head, "reused");
        t.read = field(head, "read");
        t.total = field(head, "total");
        t.context = d.substring(nl + 1);
    }

    /** Context text without the BOS marker and without blanks: this tokenizer splits words and detokenizes with extra spaces. */
    static String body(String context) {
        String s = context.startsWith("<s>") ? context.substring(3) : context;
        return s.replaceAll("\\s+", "");
    }

    static String squash(String rendered) { return rendered.replaceAll("\\s+", ""); }

    static void noLoneSurrogates(String s, String what) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) { i++; continue; }
            check(!Character.isSurrogate(c), what + ": broken character " + Integer.toHexString(c) + " at " + i);
        }
    }

    /** Starts a turn and, when it started, reads the whole reply. */
    static Turn turn(Chat chat, String prefill, int nPredict, boolean think, int threads) {
        Turn t = new Turn();
        t.rc = n.nativeStartTurn(chat.roles(), chat.contents(), prefill, nPredict, 0.7f, think, threads);
        if (t.rc != 0) { t.finish = n.nativeFinishReason(); return t; }
        debugInto(t);
        StringBuilder sb = new StringBuilder();
        String p;
        while ((p = n.nativeNextToken()) != null) { sb.append(p); t.pieces++; }
        t.reply = sb.toString();
        t.finish = n.nativeFinishReason();
        noLoneSurrogates(t.reply, "reply");
        return t;
    }

    static String words(String prefix, int count) {
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < count; i++) sb.append(" palavra").append(i);
        return sb.toString();
    }

    static void threeTurns() {
        Chat chat = new Chat().add("system", "Você é útil. Responda em português.");
        int prevPrompt = 0;
        for (int i = 1; i <= 3; i++) {
            chat.add("user", words("Pergunta " + i + ":", 25));
            Turn t = turn(chat, "", 24, true, 2);
            check(t.rc == 0, "turn " + i + " start rc=" + t.rc);
            check(t.finish == 0 || t.finish == 1, "turn " + i + " finish=" + t.finish);
            check(t.pieces > 0, "turn " + i + " produced nothing");
            check(body(t.context).equals(squash(chat.render(""))), "turn " + i + " memory is not the rendered conversation:\n" + t.context);
            if (i == 1) {
                check(t.reused == 0, "first turn reused " + t.reused);
            } else {
                // The first turns' text is still there: only the new part (plus the generation marker
                // when the memory cannot drop just its tail) is read again.
                int slack = noshift ? 14 : 4;
                check(t.reused >= prevPrompt - slack, "turn " + i + " reused " + t.reused + " of " + prevPrompt);
                check(t.read < t.total - prevPrompt + slack + 1, "turn " + i + " read " + t.read + " of " + t.total);
            }
            System.out.printf("turn %d: reused=%d read=%d total=%d pieces=%d finish=%d%n", i, t.reused, t.read, t.total, t.pieces, t.finish);
            prevPrompt = t.total;
            // The same conversation again (retry) reads almost nothing.
            if (i == 3) {
                Turn r = turn(chat, "", 8, true, 2);
                check(r.rc == 0 && r.read <= (noshift ? 20 : 2), "retry read " + r.read);
            }
            chat.add("assistant", t.reply);
        }
    }

    static void longConversation() {
        Chat chat = new Chat().add("system", "SISTEMA-FIXO instruções.");
        for (int i = 0; i < 100; i++) {
            chat.add("user", words("pergunta " + i, 6));
            chat.add("assistant", words("resposta " + i, 6));
        }
        chat.add("user", "ULTIMA-PERGUNTA?");
        check(chat.msgs.size() == 202, "setup");
        Turn t = turn(chat, "", 40, false, 2);
        check(t.rc == 0, "200 messages in context " + N_CTX + " rc=" + t.rc);
        check(t.total <= N_CTX - 4 - 40, "prompt of " + t.total + " tokens leaves no room");
        check(body(t.context).contains("SISTEMA-FIXO") && body(t.context).contains("ULTIMA-PERGUNTA?"), "system or last message lost");
        check(!body(t.context).contains("pergunta0palavra"), "oldest message not cut");
        check(t.pieces > 0, "no reply after the cut");
        // Next turn: the same cut again, so the memory is reused.
        // (a fixed answer: this random model writes text that tokenizes into many more tokens than it took)
        chat.add("assistant", "certo").add("user", "OUTRA-PERGUNTA?");
        Turn u = turn(chat, "", 40, false, 2);
        check(u.rc == 0 && body(u.context).contains("OUTRA-PERGUNTA?") && body(u.context).contains("SISTEMA-FIXO"), "second turn after the cut");
        check(u.reused > u.total / 3, "cut repeated: reused " + u.reused + " of " + u.total);
        System.out.printf("cut: total=%d then reused=%d of %d%n", t.total, u.reused, u.total);
    }

    static void tooBig() {
        Chat chat = new Chat().add("system", "curto").add("user", words("enorme", 900));
        Turn t = turn(chat, "", 40, false, 2);
        check(t.rc == 3, "message bigger than the context returned " + t.rc);
        Chat ok = new Chat().add("user", "oi");
        Turn u = turn(ok, "", 8, false, 2);
        check(u.rc == 0 && u.pieces > 0, "turn after rc=3 failed: " + u.rc);
    }

    static void prefillAndEmoji() {
        Chat chat = new Chat().add("system", "Você é útil.").add("user", "Manda emojis 🐶🐱 por favor");
        Turn t = turn(chat, "Claro: 🐶🐱", 12, true, 2);
        check(t.rc == 0, "prefill start " + t.rc);
        check(body(t.context).equals(squash(chat.render("Claro: 🐶🐱"))), "prefill or emoji changed on the way in:\n" + t.context);
        check(body(t.context).contains("🐶🐱porfavor"), "emoji lost in the user message");
    }

    /** "Continuar": the reply so far already used the room kept for replies, and there is still space for more. */
    static void continueLongReply() {
        Chat chat = new Chat().add("user", "conte uma história");
        String soFar = words("parte", N_CTX * 5 / 8 / TOKENS_PER_WORD);
        Turn t = turn(chat, soFar, N_CTX / 2, false, 2);
        check(t.rc == 0 && t.pieces > 0, "continuing a long reply: rc=" + t.rc);
        check(body(t.context).equals(squash(chat.render(soFar))), "the reply so far changed on the way in");
        Turn full = turn(chat, words("parte", N_CTX), N_CTX / 2, false, 2);
        check(full.rc == 3, "a reply that filled the context cannot go on, but returned " + full.rc);
    }

    static void bench() {
        for (int threads = 1; threads <= 2; threads++) {
            double[] b = n.nativeBench(300, 8, 2, threads);
            check(b != null && b.length == 6 && b[0] > 0 && b[2] > 0 && b[4] > 0 && b[5] > 0, "bench with " + threads + " thread(s)");
            System.out.printf("bench threads=%d pp=%.1f±%.1f tg=%.1f±%.1f size=%.0f params=%.0f%n", threads, b[0], b[1], b[2], b[3], b[4], b[5]);
        }
        Turn t = turn(new Chat().add("user", "depois do teste"), "", 4, false, 2);
        check(t.rc == 0 && t.reused == 0, "turn after bench: rc=" + t.rc + " reused=" + t.reused);
    }

    /** "Parar" during the speed test: the native loop ends soon, and the next conversation starts from a clean memory. */
    static void cancelBench(int pp, int tg) throws Exception {
        AtomicLong cancelAt = new AtomicLong();
        Thread canceller = new Thread(() -> {
            try { Thread.sleep(40); } catch (InterruptedException e) { return; }
            cancelAt.set(System.nanoTime());
            n.nativeCancel();
        });
        canceller.start();
        double[] b = n.nativeBench(pp, tg, 10, 1);
        long end = System.nanoTime();
        canceller.join();
        check(b == null, "the speed test ended before the cancel: make it longer");
        long ms = (end - cancelAt.get()) / 1_000_000;
        check(ms < 2000, "cancelling the speed test took " + ms + " ms");
        Chat chat = new Chat().add("user", "depois de parar o teste");
        Turn t = turn(chat, "", 6, false, 2);
        check(t.rc == 0 && t.reused == 0 && t.pieces > 0, "turn after a cancelled speed test: rc=" + t.rc + " reused=" + t.reused);
        check(body(t.context).equals(squash(chat.render(""))), "a cancelled speed test left text behind:\n" + t.context);
        System.out.println("cancel in the speed test (pp=" + pp + " tg=" + tg + "): stopped in " + ms + " ms");
    }

    /** Cancel from another thread while the conversation is being read, and while the reply is written. */
    static void cancel() throws Exception {
        Chat big = new Chat().add("user", words("longa", 85));
        // Cancel arrives while reading.
        for (int attempt = 0; ; attempt++) {
            CountDownLatch go = new CountDownLatch(1);
            AtomicLong cancelAt = new AtomicLong();
            long delayMs = 40 >> attempt;
            Thread canceller = new Thread(() -> {
                try { go.await(); Thread.sleep(delayMs); } catch (InterruptedException e) { return; }
                cancelAt.set(System.nanoTime());
                n.nativeCancel();
            });
            canceller.start();
            go.countDown();
            int rc = n.nativeStartTurn(big.roles(), big.contents(), "", 20, 0.7f, false, 1);
            long end = System.nanoTime();
            canceller.join();
            if (rc == 0 && attempt < 4) {  // read ended before the cancel: try sooner
                while (n.nativeNextToken() != null) {}
                continue;
            }
            check(rc == 4, "cancel during the read returned " + rc);
            long ms = (end - cancelAt.get()) / 1_000_000;
            check(ms < 2000, "cancel took " + ms + " ms");
            check(n.nativeFinishReason() == 2, "finish reason after cancel in the read: " + n.nativeFinishReason());
            check(n.nativeNextToken() == null, "reply after cancelled read");
            System.out.println("cancel in the read: rc=4 in " + ms + " ms");
            break;
        }
        Turn after = turn(new Chat().add("user", "de novo"), "", 6, false, 1);
        check(after.rc == 0 && after.pieces > 0 && body(after.context).equals(squash(new Chat().add("user", "de novo").render(""))),
                "turn after cancelled read: rc=" + after.rc);

        // A cancel sent while nothing runs must not leak into the next turn.
        n.nativeCancel();
        Turn clean = turn(new Chat().add("user", "sem cancelar"), "", 6, false, 1);
        check(clean.rc == 0 && clean.pieces > 0, "stale cancel broke the next turn: rc=" + clean.rc);

        // Cancel arrives while writing the reply.
        Chat small = new Chat().add("user", "escreve bastante");
        check(n.nativeStartTurn(small.roles(), small.contents(), "", 400, 0.7f, false, 1) == 0, "start before cancelled reply");
        Thread canceller = new Thread(() -> {
            try { Thread.sleep(30); } catch (InterruptedException e) { return; }
            n.nativeCancel();
        });
        canceller.start();
        int pieces = 0;
        long t0 = System.nanoTime();
        while (n.nativeNextToken() != null) pieces++;
        canceller.join();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        check(n.nativeFinishReason() == 2, "finish reason after cancel in the reply: " + n.nativeFinishReason() + " (" + pieces + " pieces)");
        check(pieces < 400, "reply was not interrupted");
        System.out.printf("cancel in the reply: finish=2 after %d pieces, %d ms%n", pieces, ms);
        Turn next = turn(small, "", 6, false, 1);
        check(next.rc == 0 && next.pieces > 0, "turn after cancelled reply: rc=" + next.rc);
    }

    public static void main(String[] a) throws Exception {
        System.load(a[0]);
        noshift = a.length > 4 && a[4].equals("noshift");
        n = new LlamaNative();
        System.out.println("init=" + n.nativeInit(a[1], false));
        for (boolean lite : new boolean[]{false, true}) {
            System.out.println("== lite=" + lite);
            check(n.nativeLoad(a[2], N_CTX, 2, lite) == 0, "load " + a[2]);
            threeTurns();
            longConversation();
            tooBig();
            prefillAndEmoji();
            continueLongReply();
            bench();
            n.nativeUnload();
            check(n.nativeLoad(a[3], N_CTX, 1, lite) == 0, "load " + a[3]);
            cancel();
            cancelBench(400, 1);
            cancelBench(1, 400);
            n.nativeUnload();
        }
        System.out.println("SMOKE OK");
    }
}
