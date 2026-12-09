#!/usr/bin/env python3
"""Loop a 128 kbps MP3 with a repeatable ICY sequence on local port 8765."""

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from itertools import count
from pathlib import Path
from time import monotonic, sleep


INTERVAL_BYTES = 16_000   # One second of 128 kbps audio.
UPDATES = {
    4: "StreamTitle='Artist - First';",
    5: "StreamTitle='Artist - First';",
    7: "StreamUrl='https://example.com/station';",
    12: "StreamTitle='Artist - Second';",
    19: "StreamTitle='';",
    24: "StreamTitle='Artist - Third';",
}


def icy_block(text):
    payload = text.encode("utf-8")
    blocks = (len(payload) + 15) // 16
    return bytes([blocks]) + payload.ljust(blocks * 16, b"\x00")


def serve(audio, port):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path != "/radio.mp3":
                self.send_error(404)
                return
            icy = self.headers.get("Icy-MetaData") == "1"
            self.log_message("playback request (ICY=%s)", icy)
            self.send_response(200)
            self.send_header("Content-Type", "audio/mpeg")
            if icy:
                self.send_header("icy-metaint", str(INTERVAL_BYTES))
            self.end_headers()
            offset = 0
            start = monotonic()
            try:
                for step in count():
                    # Send one second of data at a time without accumulating timer drift.
                    sleep(max(0, start + step - monotonic()))
                    end = offset + INTERVAL_BYTES
                    self.wfile.write(audio[offset:end])
                    offset = end % len(audio)
                    if end > len(audio):
                        self.wfile.write(audio[:offset])
                    if icy:
                        self.wfile.write(icy_block(UPDATES.get(step, "")))
            except (BrokenPipeError, ConnectionResetError):
                self.log_message("playback connection closed")

    with ThreadingHTTPServer(("127.0.0.1", port), Handler) as server:
        print(f"http://127.0.0.1:{port}/radio.mp3", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mp3", type=Path, help="128 kbps CBR MP3 without ID3 or Xing headers")
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()
    data = args.mp3.read_bytes()
    if len(data) < INTERVAL_BYTES:
        parser.error("MP3 must contain at least one second of audio")
    serve(data, args.port)
