# Builds a tiny random llama GGUF (vocab copied from a llama.cpp vocab file) for the JNI smoke test.
# usage: mkmodel.py <vocab.gguf> <out.gguf> <n_embd> [n_layers]
import sys, numpy as np, gguf
src, dst = sys.argv[1], sys.argv[2]
r = gguf.GGUFReader(src)
w = gguf.GGUFWriter(dst, "llama")
n_vocab = None
for f in r.fields.values():
    if not f.name.startswith("tokenizer."): continue
    t = f.types[0]
    if t == gguf.GGUFValueType.ARRAY:
        et = f.types[1]
        vals = [f.parts[i] for i in f.data]
        if et == gguf.GGUFValueType.STRING:
            vals = [bytes(v).decode("utf-8", "replace") for v in vals]
            if f.name == "tokenizer.ggml.tokens": n_vocab = len(vals)
        else:
            vals = [v.tolist()[0] for v in vals]
        w.add_key_value(f.name, vals, t, sub_type=et)
    elif t == gguf.GGUFValueType.STRING:
        w.add_key_value(f.name, bytes(f.parts[f.data[0]]).decode(), t)
    else:
        w.add_key_value(f.name, f.parts[f.data[0]].tolist()[0], t)
E, L, H, FF, CTX = int(sys.argv[3]), int(sys.argv[4]) if len(sys.argv) > 4 else 2, 4, 128, 512
w.add_context_length(CTX); w.add_embedding_length(E); w.add_block_count(L)
w.add_feed_forward_length(FF); w.add_head_count(H); w.add_head_count_kv(H)
w.add_rope_dimension_count(E // H); w.add_layer_norm_rms_eps(1e-5); w.add_file_type(0)
w.add_chat_template("{% for m in messages %}<|{{ m.role }}|>{{ m.content }}\n{% endfor %}{% if add_generation_prompt %}<|assistant|>{% endif %}")
rng = np.random.default_rng(0)
t = lambda *s: (rng.standard_normal(s) * 0.02).astype(np.float32)
w.add_tensor("token_embd.weight", t(n_vocab, E))
for i in range(L):
    w.add_tensor(f"blk.{i}.attn_norm.weight", np.ones(E, np.float32))
    for n in ("q", "k", "v", "output"): w.add_tensor(f"blk.{i}.attn_{n}.weight", t(E, E))
    w.add_tensor(f"blk.{i}.ffn_norm.weight", np.ones(E, np.float32))
    w.add_tensor(f"blk.{i}.ffn_gate.weight", t(FF, E)); w.add_tensor(f"blk.{i}.ffn_up.weight", t(FF, E))
    w.add_tensor(f"blk.{i}.ffn_down.weight", t(E, FF))
w.add_tensor("output_norm.weight", np.ones(E, np.float32)); w.add_tensor("output.weight", t(n_vocab, E))
w.write_header_to_file(); w.write_kv_data_to_file(); w.write_tensors_to_file(); w.close()
print("ok", n_vocab)
