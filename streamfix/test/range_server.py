"""Test HTTP server for the parallel streaming engine.

Paths: /<mode>/<name>, where mode is one of
  ok      - normal Range support (206 + Content-Range)
  norange - ignores Range, always 200 with the full body
  flaky   - like ok, but ~20% of responses are 503 or drop the connection mid-body
  slow    - like ok, throttled to SLOW_BPS per connection (models a debrid CDN)
  small   - a 1 MB file
  limit2  - like slow, but answers 403 while 2 other requests are in flight (debrid connection cap)
  crawl   - like slow, but 256 KB/s (2 Mbps)
  gone    - 404 for everything
  html    - 200 with an HTML page, as a dead file host often answers
  /hls/master.m3u8 -> low.m3u8 (2 Mbps) / high.m3u8 (6 Mbps) -> seg0.ts (1 MB, 4 MB/s)
  stall   - like slow, but the first request at 4 MB and at 12 MB send 64 KB and then hang
GET /stats returns the number of media requests served so far; /reset zeroes it.
"""
import os
import random
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BIG = os.urandom(int(sys.argv[2]) if len(sys.argv) > 2 else 64 * 1024 * 1024)
SMALL = BIG[: 1024 * 1024]
SLOW_BPS = 4 * 1024 * 1024
lock = threading.Lock()
count = 0
starts = []
rng = random.Random(7)
inflight = {}
stalled = set()


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def do_GET(self):
        global count
        if self.path == "/stats":
            return self._send(200, str(count).encode())
        if self.path == "/starts":
            with lock:
                return self._send(200, ",".join(map(str, starts)).encode())
        if self.path == "/reset":
            with lock:
                count = 0
                starts.clear()
            return self._send(200, b"0")
        parts = self.path.split("/")
        mode = parts[1] if len(parts) > 2 else "ok"
        if mode == "gone":
            return self._send(404, b"not found")
        if mode == "html":
            return self._send(200, b"<html><body>File removed</body></html>", "text/html; charset=utf-8")
        if mode == "hls":
            name = parts[2]
            pl = "application/vnd.apple.mpegurl"
            if name == "master.m3u8":
                return self._send(200, b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nlow.m3u8\n"
                                  b"#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080\nhigh.m3u8\n", pl)
            if name.endswith(".m3u8"):
                return self._send(200, b"#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nseg0.ts\n#EXT-X-ENDLIST\n", pl)
            self.send_response(200)
            self.send_header("Content-Type", "video/mp2t")
            self.send_header("Content-Length", str(1 << 20))
            self.end_headers()
            for i in range(0, 1 << 20, 65536):
                self.wfile.write(BIG[i:i + 65536])
                time.sleep(65536 / SLOW_BPS)
            return
        data = SMALL if mode == "small" else BIG
        with lock:
            count += 1
        rng_header = self.headers.get("Range")
        m = re.match(r"bytes=(\d+)-(\d*)", rng_header or "")
        if mode == "norange" or not m:
            return self._send(200, data, "video/x-matroska")
        start = int(m.group(1))
        with lock:
            starts.append(start)
        end = int(m.group(2)) if m.group(2) else len(data) - 1
        end = min(end, len(data) - 1)
        if start >= len(data):
            self.send_response(416)
            self.send_header("Content-Range", "bytes */%d" % len(data))
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        body = data[start : end + 1]
        if mode == "limit2":
            with lock:
                if inflight.get(mode, 0) >= 2:
                    return self._send(403, b"too many connections")
                inflight[mode] = inflight.get(mode, 0) + 1
            try:
                return self._body(start, end, data, body, "slow")
            finally:
                with lock:
                    inflight[mode] -= 1
        return self._body(start, end, data, body, mode)

    def _body(self, start, end, data, body, mode):
        if mode == "flaky":
            r = rng.random()
            if r < 0.10:
                return self._send(503, b"busy")
        self.send_response(206)
        self.send_header("Content-Type", "video/x-matroska")
        self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, len(data)))
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()
        if mode == "flaky" and rng.random() < 0.10:
            self.wfile.write(body[: len(body) // 3])
            self.wfile.flush()
            self.close_connection = True
            return
        first = False
        if mode == "stall" and start in (4 << 20, 12 << 20):
            with lock:
                first = start not in stalled
                stalled.add(start)
        if first:
            self.wfile.write(body[: 64 * 1024])
            self.wfile.flush()
            time.sleep(120)
            return
        if mode == "crawl":
            for i in range(0, len(body), 16384):
                self.wfile.write(body[i : i + 16384])
                time.sleep(16384 / (256 * 1024))
            return
        if mode in ("slow", "stall"):
            step = 64 * 1024
            for i in range(0, len(body), step):
                self.wfile.write(body[i : i + step])
                time.sleep(step / SLOW_BPS)
            return
        self.wfile.write(body)

    def _send(self, code, body, ctype="text/plain"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    out = sys.argv[3] if len(sys.argv) > 3 else None
    if out:
        with open(out, "wb") as f:
            f.write(BIG)
    ThreadingHTTPServer(("127.0.0.2", int(sys.argv[1])), H).serve_forever()
