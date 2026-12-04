"""Local mock merchant receiver; supports merchant-service (t=...,v1=...) and legacy (sha256=...) signatures."""
import argparse
import hashlib
import hmac
import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def load_env_value(key_name):
    env_file = Path(__file__).resolve().parents[1] / '.env'
    if not env_file.exists():
        return ''
    for line in env_file.read_text(encoding='utf-8-sig').splitlines():
        key, separator, value = line.partition('=')
        if separator and key.strip() == key_name:
            return value.strip().strip('"\'')
    return ''


def verify_v1_signature(secret_bytes, header_value, body_bytes):
    parts = {}
    for item in header_value.split(','):
        k, sep, v = item.strip().partition('=')
        if sep:
            parts[k.strip().lower()] = v.strip()
    ts = parts.get('t', '')
    v1 = parts.get('v1', '')
    if not ts or not v1:
        return False
    signed_payload = ts.encode('utf-8') + b'.' + body_bytes
    expected = hmac.new(secret_bytes, signed_payload, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, v1)


class Receiver(BaseHTTPRequestHandler):
    secret = b''
    legacy_secret = b''

    def reply(self, status, message):
        data = json.dumps({'message': message}).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self.reply(200 if self.path == '/health' else 404,
                   'Mock receiver ready' if self.path == '/health' else 'Not found')

    def do_POST(self):
        self.connection.settimeout(5)
        if self.path != '/webhooks/swiftdrop':
            return self.reply(404, 'Not found')
        try:
            length = int(self.headers.get('Content-Length', '0'))
            if not 0 < length <= 65536:
                return self.reply(413, 'Invalid payload size')
            body = self.rfile.read(length)
            sig_header = self.headers.get('X-SwiftDrop-Signature', '')

            verified = False
            if 'v1=' in sig_header and self.secret:
                verified = verify_v1_signature(self.secret, sig_header, body)
            elif sig_header.startswith('sha256=') and self.legacy_secret:
                expected = 'sha256=' + hmac.new(self.legacy_secret, body, hashlib.sha256).hexdigest()
                verified = hmac.compare_digest(expected, sig_header)

            if not verified:
                print(
                    f'[401 Invalid signature] Webhook reached receiver, but --secret did not match X-SwiftDrop-Signature ({sig_header[:36]}...)',
                    flush=True,
                )
                return self.reply(401, 'Invalid signature')

            event = json.loads(body)
            if not isinstance(event, dict):
                return self.reply(400, 'Invalid JSON payload')
        except (ValueError, TimeoutError):
            return self.reply(400, 'Invalid request')

        event_type = event.get('eventType') or event.get('event') or 'unknown'
        tracking = event.get('trackingNumber') or (event.get('data') or {}).get('trackingNumber') or '-'
        event_id = self.headers.get('X-SwiftDrop-Event-Id') or event.get('eventId') or '-'
        print(f'\n[200 OK] Verified webhook received: event={event_type} tracking={tracking} eventId={event_id}', flush=True)
        print(json.dumps(event, indent=2), flush=True)
        self.reply(200, 'Signature verified; webhook accepted')

    def log_message(self, format, *args):
        pass


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description='SwiftDrop local mock webhook receiver')
    parser.add_argument('--secret', default=os.environ.get('MERCHANT_WEBHOOK_SECRET') or load_env_value('MERCHANT_WEBHOOK_SECRET'),
                        help='Endpoint signing secret (whsec_...) from Register Webhook')
    parser.add_argument('--port', type=int, default=9091)
    args = parser.parse_args()

    legacy = load_env_value('WEBHOOK_LOCAL_SIGNING_SECRET')
    if not args.secret and not legacy:
        raise SystemExit('Provide --secret whsec_... (or set MERCHANT_WEBHOOK_SECRET) before starting.')

    Receiver.secret = args.secret.encode('utf-8') if args.secret else b''
    Receiver.legacy_secret = legacy.encode('utf-8') if legacy else b''
    server = ThreadingHTTPServer(('127.0.0.1', args.port), Receiver)
    print(f'Mock receiver listening: http://127.0.0.1:{args.port}/webhooks/swiftdrop', flush=True)
    if args.secret:
        print(f'Using endpoint secret: {args.secret[:12]}...', flush=True)
    else:
        print('WARNING: --secret whsec_... was not provided! Pass --secret <whsec_...> from the Webhooks UI.', flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
