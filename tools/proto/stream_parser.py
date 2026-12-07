"""Prototype of the stdout stream parser (ported 1:1 to Kotlin in engine/StreamParser.kt)."""
import json

MARKER = "PyTorchObserver"
WS = (0x20, 0x0A, 0x0D, 0x09)


class Utf8Chunker:
    """Decode bytes -> str, keeping an incomplete multi-byte tail for the next call."""

    def __init__(self):
        self.pending = b""

    def decode(self, data: bytes) -> str:
        all_ = self.pending + data
        end = len(all_)
        i = end - 1
        back = 0
        while i >= 0 and back < 4:
            b = all_[i]
            if (b & 0xC0) == 0x80:  # continuation byte
                i -= 1
                back += 1
                continue
            if b >= 0xF0:
                need = 4
            elif b >= 0xE0:
                need = 3
            elif b >= 0xC0:
                need = 2
            else:
                need = 1
            if need > (end - i):
                end = i  # incomplete sequence at the tail
            break
        self.pending = all_[end:]
        return all_[:end].decode("utf-8", errors="replace")

    def flush(self) -> str:
        out = self.pending.decode("utf-8", errors="replace")
        self.pending = b""
        return out


class StreamParser:
    CORE, TRAILING, DONE = 0, 1, 2

    def __init__(self, prompt: str, stops):
        self.prompt_bytes = prompt.encode("utf-8")
        n = len(self.prompt_bytes)
        core = n
        while core > 0 and self.prompt_bytes[core - 1] in WS:
            core -= 1
        self.core_len = core
        self.echo_pos = 0
        self.echo_state = self.DONE if core == 0 else self.CORE
        self.saw_echo = False
        self.chunker = Utf8Chunker()
        self.stops = [s for s in stops if s] + [MARKER]
        self.max_stop = max(len(s) for s in self.stops)
        self.raw = ""
        self.emitted = 0
        self.started = False
        self.stop_idx = -1
        self.stop_seq = None

    @property
    def stopped(self):
        return self.stop_idx >= 0

    def feed(self, data: bytes) -> str:
        i = 0
        n = len(data)
        out = bytearray()
        while self.echo_state != self.DONE and i < n:
            if self.echo_state == self.CORE:
                if data[i] == self.prompt_bytes[self.echo_pos]:
                    self.echo_pos += 1
                    i += 1
                    if self.echo_pos == self.core_len:
                        self.saw_echo = True
                        self.echo_state = (self.DONE if self.core_len == len(self.prompt_bytes)
                                           else self.TRAILING)
                else:
                    # not an echo: what we matched so far is real output
                    out += self.prompt_bytes[: self.echo_pos]
                    self.echo_state = self.DONE
            else:  # TRAILING: optional trailing whitespace of the prompt
                if data[i] == self.prompt_bytes[self.echo_pos]:
                    self.echo_pos += 1
                    i += 1
                    if self.echo_pos == len(self.prompt_bytes):
                        self.echo_state = self.DONE
                else:
                    self.echo_state = self.DONE
        if self.echo_state == self.DONE and i < n:
            out += data[i:]
        if not out:
            return ""
        return self._feed_text(self.chunker.decode(bytes(out)))

    def _trim_lead(self, s: str) -> str:
        if self.started or not s:
            return s
        r = s.lstrip()
        if r:
            self.started = True
        return r

    def _feed_text(self, text: str) -> str:
        if not text:
            return ""
        self.raw += text
        if self.stop_idx >= 0:
            return ""
        start = max(0, self.emitted - (self.max_stop - 1))
        hit = -1
        hit_seq = None
        for s in self.stops:
            k = self.raw.find(s, start)
            if k >= 0 and (hit < 0 or k < hit):
                hit = k
                hit_seq = s
        if hit >= 0:
            out = self.raw[self.emitted:hit]
            self.emitted = hit
            self.stop_idx = hit
            self.stop_seq = hit_seq
            return self._trim_lead(out)
        hold = 0
        avail = len(self.raw) - self.emitted
        for s in self.stops:
            m = min(len(s) - 1, avail)
            for k in range(m, 0, -1):
                if self.raw.endswith(s[:k]):
                    hold = max(hold, k)
                    break
        end = len(self.raw) - hold
        out = self.raw[self.emitted:end]
        self.emitted = end
        return self._trim_lead(out)

    def finish(self) -> str:
        tail = self.chunker.flush()
        if tail:
            self.raw += tail
        if self.stop_idx >= 0:
            return ""
        out = self.raw[self.emitted:]
        self.emitted = len(self.raw)
        return self._trim_lead(out)

    def stats(self):
        i = self.raw.rfind(MARKER)
        if i < 0:
            return None
        a = self.raw.find("{", i)
        if a < 0:
            return None
        b = self.raw.find("}", a)
        if b < 0:
            return None
        try:
            return json.loads(self.raw[a:b + 1])
        except Exception:
            return None
