"""Serves the "published" build to the emulator: update-server.py <port> <dir>

Like `python3 -m http.server`, but waits a moment before closing a connection:
the Android emulator's network can lose the last few bytes of a large download
when the server closes straight after sending them.
"""
import functools
import http.server
import sys
import time


class Handler(http.server.SimpleHTTPRequestHandler):
    def finish(self):
        try:
            self.wfile.flush()
            time.sleep(3)
        finally:
            super().finish()


http.server.ThreadingHTTPServer(
    ("0.0.0.0", int(sys.argv[1])), functools.partial(Handler, directory=sys.argv[2])
).serve_forever()
