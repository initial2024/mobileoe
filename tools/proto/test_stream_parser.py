import random, json
from stream_parser import StreamParser, MARKER

STATS = {"prompt_tokens": 12, "generated_tokens": 5, "model_load_start_ms": 1, "model_load_end_ms": 2,
         "inference_start_ms": 10, "inference_end_ms": 110, "prompt_eval_end_ms": 30, "first_token_ms": 35,
         "aggregate_sampling_time_ms": 3, "SCALING_FACTOR_UNITS_PER_SECOND": 1000}
STATS_LINE = MARKER + " " + json.dumps(STATS, separators=(",", ":")) + "\n"
PROMPT = "<|begin_of_text|><|header_start|>user<|header_end|>\n\nWho are you?<|eot|><|header_start|>assistant<|header_end|>\n\n"
PROMPT_TRIMMED = PROMPT.rstrip()
STOPS = ["<|eot|>", "<|header_start|>", "<|end_of_text|>"]
CHUNKS = (1, 2, 3, 5, 7, 13, 64, 4096)


def run(stream: bytes, prompt=PROMPT, stops=STOPS, seed=0, max_chunk=7):
    p = StreamParser(prompt, stops)
    out = []
    i = 0
    rng = random.Random(seed)
    while i < len(stream):
        n = rng.randint(1, max_chunk)
        out.append(p.feed(stream[i:i + n]))
        i += n
    out.append(p.finish())
    return "".join(out), p


def run_fixed(stream: bytes, chunk: int, **kw):
    p = StreamParser(kw.get("prompt", PROMPT), kw.get("stops", STOPS))
    out = []
    for i in range(0, len(stream), chunk):
        out.append(p.feed(stream[i:i + chunk]))
    out.append(p.finish())
    return "".join(out), p


def check(name, got, exp):
    assert got == exp, f"{name}: got {got!r} expected {exp!r}"

n_ok = 0
rng = random.Random(1234)
replies = [
    "I'm MobileMoE, developed by Meta AI.",
    "你好，我是 MobileMoE 😀 — 一个端侧模型。",
    "",
    "<b>bold</b> and <|e not a stop",
    "Line1\n\nLine2 with `code` and **bold**",
    "x" * 3000,
    "emoji 🚀🚀🚀 mix 汉字 ça va",
]
for trial in range(300):
    reply = rng.choice(replies)
    for echo in ("full", "trimmed", "none"):
        pre = {"full": PROMPT, "trimmed": PROMPT_TRIMMED, "none": ""}[echo]
        stream = (pre + reply + "<|eot|>" + STATS_LINE).encode("utf-8")
        for mc in CHUNKS:
            text, p = run(stream, seed=trial * 31 + mc, max_chunk=mc)
            check(f"reply echo={echo} mc={mc}", text, reply)
            st = p.stats()
            assert st and st["generated_tokens"] == 5, (st, reply[:20])
            assert p.stopped and p.stop_seq == "<|eot|>"
            n_ok += 1

# --- cases borrowed from the reference module's self test --------------------------------------
for mc in CHUNKS:
    # no stop marker keeps the runner's trailing newline
    text, p = run_fixed((PROMPT + "Hi\n").encode(), mc)
    check("keeps runner newline", text, "Hi\n")
    # leading whitespace dropped
    text, p = run_fixed((PROMPT + " Answer").encode(), mc)
    check("leading ws dropped", text, "Answer")
    # partial stop flushed at EOF
    text, p = run_fixed((PROMPT + "abc<|e").encode(), mc)
    check("partial stop flushed", text, "abc<|e")
    # text after stop dropped
    text, p = run_fixed((PROMPT + "A<|eot|>B").encode(), mc)
    check("text after stop dropped", text, "A")
    # output merely looks like the prompt prefix -> not an echo
    text, p = run_fixed(b"Hello there", mc, prompt="Hello world", stops=STOPS)
    check("prefix-like output is not echo", text, "Hello there")
    # raw completion: echo + continuation
    text, p = run_fixed(b"Once upon a time, there was a cat.\n", mc, prompt="Once upon a time", stops=[])
    check("raw continuation", text, ", there was a cat.\n"[0:0] + ", there was a cat.\n".lstrip())
    # trailing whitespace of the prompt echoed partially
    text, p = run_fixed((PROMPT[:-1] + "Hello<|eot|>").encode(), mc)
    check("half trailing ws", text, "Hello")
    n_ok += 7

# custom stop mid reply
text, p = run((PROMPT + "Sure thing.\nUser: next question").encode(), stops=["\nUser:"], max_chunk=4)
check("custom stop", text, "Sure thing.")
# reply begins with '<' while echo is on
text, p = run((PROMPT + "<b>x</b>" + "<|eot|>").encode(), max_chunk=1)
check("lt-after-echo", text, "<b>x</b>")
# empty prompt
text, p = run(("hi" + "<|eot|>").encode(), prompt="", max_chunk=1)
check("empty prompt", text, "hi")
# truncated stream mid-echo (crash): nothing emitted
text, p = run(PROMPT[:20].encode(), max_chunk=3)
check("crash-mid-echo", text, "")
assert not p.saw_echo
# saw_echo flags
text, p = run((PROMPT + "x<|eot|>").encode(), max_chunk=5)
assert p.saw_echo and p.stopped
text, p = run(b"plain", max_chunk=5)
assert not p.saw_echo and not p.stopped
print("OK", n_ok, "combinations")
