#!/usr/bin/env bash
# Host smoke test for app/src/main/cpp/llm_jni.cpp: builds llama.cpp for the
# host, compiles the JNI bridge against it, creates a tiny random GGUF model
# and drives the same native calls the app makes (load, chat turns, history
# replay, bench) in normal and lite mode.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
HERE="$ROOT/tools/jni-smoke"
OUT="${OUT:-$ROOT/build/jni-smoke}"
L="$ROOT/third_party/llama.cpp"
JH=$(dirname "$(dirname "$(readlink -f "$(which javac)")")")
mkdir -p "$OUT"

cmake -S "$L" -B "$OUT/llama" -G Ninja -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON \
  -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_APP=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_OPENSSL=OFF -DGGML_NATIVE=OFF > "$OUT/cmake.log"
ninja -C "$OUT/llama" llama llama-common > "$OUT/ninja.log"

# Two builds: normal, and one that forces the no-shift path used by recurrent/hybrid models.
for v in normal noshift; do
  extra=""; [ "$v" = noshift ] && extra="-DLOCALLLM_FORCE_NO_SHIFT"
  g++ -std=c++17 -w -fPIC -shared -O1 $extra -I"$HERE/stub" -I"$JH/include" -I"$JH/include/linux" \
    -I"$L" -I"$L/common" -I"$L/include" -I"$L/ggml/include" -I"$L/ggml/src" \
    "$ROOT/app/src/main/cpp/llm_jni.cpp" -L"$OUT/llama/bin" -lllama -lllama-common -lggml -lggml-base \
    -o "$OUT/libllm_$v.so"
done

python3 -m venv "$OUT/venv"
"$OUT/venv/bin/pip" -q install numpy "$L/gguf-py"
"$OUT/venv/bin/python" -I "$HERE/mkmodel.py" "$L/models/ggml-vocab-llama-spm.gguf" "$OUT/tiny.gguf" 128

javac -d "$OUT/classes" "$HERE/java/app/localllm/engine/LlamaNative.java"
for v in normal noshift; do
  echo "== $v"
  LD_LIBRARY_PATH="$OUT/llama/bin" java -cp "$OUT/classes" app.localllm.engine.LlamaNative \
    "$OUT/libllm_$v.so" "$OUT/llama/bin" "$OUT/tiny.gguf" 2>"$OUT/stderr_$v.txt" | tee "$OUT/result_$v.txt"
  grep -q "SMOKE OK" "$OUT/result_$v.txt"
done
grep -q "context rebuilt" "$OUT/stderr_noshift.txt" && echo "rebuild path exercised"
