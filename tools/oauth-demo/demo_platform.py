#!/usr/bin/env python3
"""
Demo AI platform for UCP identity linking (OAuth 2.0 Authorization Code + PKCE).

It plays the "platform" role of the UCP spec, as a native/desktop agent would:
  1. discovers the business authorization server (RFC 8414),
  2. opens the browser on the authorization endpoint with PKCE (S256) and state,
  3. receives the redirect on a loopback address (RFC 8252), checks state and iss (RFC 9207),
  4. exchanges the code for tokens (public client: no secret, PKCE only),
  5. calls UCP MCP tools as the linked customer, and can refresh or revoke the tokens.

Only the Python standard library is used. Run against the local stack:
    python tools/oauth-demo/demo_platform.py --base-url http://localhost:8080

The client must be registered in UCP_OAUTH_CLIENTS with redirect URI http://127.0.0.1/callback,
or pass --register to self-register through Dynamic Client Registration (RFC 7591) first.
"""
import argparse
import base64
import hashlib
import http.server
import json
import secrets
import sys
import threading
import urllib.error
import urllib.parse
import urllib.request
import webbrowser

DEFAULT_SCOPES = "dev.ucp.shopping.checkout:manage dev.ucp.shopping.order:read"


def http_json(method, url, data=None, headers=None, form=False):
    headers = dict(headers or {})
    body = None
    if data is not None:
        if form:
            body = urllib.parse.urlencode(data).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            body = json.dumps(data).encode()
            headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as res:
            raw = res.read().decode() or "null"
            return res.status, json.loads(raw), dict(res.headers)
    except urllib.error.HTTPError as err:
        raw = err.read().decode() or "null"
        try:
            payload = json.loads(raw)
        except ValueError:
            payload = raw
        return err.code, payload, dict(err.headers)


def pkce_pair():
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    return verifier, challenge


def wait_for_callback():
    """Starts a one-shot loopback server on an ephemeral port; returns (redirect_uri, result holder, server)."""
    result = {}
    done = threading.Event()

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path != "/callback":
                self.send_response(404)
                self.end_headers()
                return
            result.update({k: v[0] for k, v in urllib.parse.parse_qs(parsed.query).items()})
            ok = "code" in result
            msg = ("Liên kết thành công. Bạn có thể quay lại cửa sổ terminal." if ok
                   else "Liên kết không thành công: " + result.get("error", "unknown"))
            body = ("<html><meta charset='utf-8'><body style='font-family:sans-serif;padding:40px'>"
                    "<h2>Demo AI Assistant</h2><p>%s</p></body></html>" % msg).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            done.set()

        def log_message(self, *args):
            pass

    server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return "http://127.0.0.1:%d/callback" % server.server_address[1], result, done, server


def call_tool(base, access_token, tool, arguments=None):
    payload = {"jsonrpc": "2.0", "id": secrets.randbelow(10_000), "method": "tools/call",
               "params": {"name": tool, "arguments": arguments or {}}}
    status, body, headers = http_json("POST", base + "/ucp/mcp", payload,
                                      {"Authorization": "Bearer " + access_token})
    print("\n  HTTP %s" % status)
    if status in (401, 403):
        print("  WWW-Authenticate:", headers.get("WWW-Authenticate"))
    print("  " + json.dumps(body, ensure_ascii=False, indent=2)[:1500].replace("\n", "\n  "))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base-url", default="http://localhost:8080", help="Business origin (gateway)")
    ap.add_argument("--client-id", default="demo-ai-assistant")
    ap.add_argument("--register", action="store_true",
                    help="Register a new public client through Dynamic Client Registration (RFC 7591)")
    ap.add_argument("--client-name", default="Demo AI Assistant (DCR)")
    ap.add_argument("--scope", default=DEFAULT_SCOPES)
    args = ap.parse_args()
    base = args.base_url.rstrip("/")

    print("1) Discovery: %s/.well-known/oauth-authorization-server" % base)
    status, meta, _ = http_json("GET", base + "/.well-known/oauth-authorization-server")
    if status != 200:
        sys.exit("   Discovery failed: HTTP %s %s" % (status, meta))
    issuer = meta["issuer"]
    print("   issuer=%s\n   scopes_supported=%s" % (issuer, meta.get("scopes_supported")))

    verifier, challenge = pkce_pair()
    state = secrets.token_urlsafe(16)
    redirect_uri, result, done, server = wait_for_callback()
    client_id = args.client_id
    if args.register:
        print("\n1b) Dynamic Client Registration (RFC 7591): %s" % meta["registration_endpoint"])
        status, reg, _ = http_json("POST", meta["registration_endpoint"], {
            "client_name": args.client_name,
            "redirect_uris": [redirect_uri],
            "grant_types": ["authorization_code", "refresh_token"],
            "response_types": ["code"],
            "token_endpoint_auth_method": "none",
            "scope": args.scope,
        })
        if status != 201:
            sys.exit("   Registration failed: HTTP %s %s" % (status, reg))
        client_id = reg["client_id"]
        print("   client_id=%s (public client, no secret)" % client_id)
    authorize_url = meta["authorization_endpoint"] + "?" + urllib.parse.urlencode({
        "response_type": "code", "client_id": client_id, "redirect_uri": redirect_uri,
        "scope": args.scope, "state": state, "code_challenge": challenge, "code_challenge_method": "S256",
    })
    print("\n2) Mở trình duyệt để khách hàng đăng nhập và đồng ý cấp quyền:\n   " + authorize_url)
    webbrowser.open(authorize_url)
    print("   Đang chờ redirect về %s ..." % redirect_uri)
    done.wait()
    server.shutdown()

    if "error" in result:
        sys.exit("   Authorization failed: %s (%s)" % (result["error"], result.get("error_description", "")))
    if result.get("state") != state:
        sys.exit("   state mismatch: discarding the response")
    if result.get("iss") != issuer:
        sys.exit("   iss mismatch (%s != %s): discarding the response (RFC 9207)" % (result.get("iss"), issuer))
    print("   Nhận code; state và iss hợp lệ.")

    print("\n3) Đổi code lấy token tại", meta["token_endpoint"])
    status, tokens, _ = http_json("POST", meta["token_endpoint"], {
        "grant_type": "authorization_code", "code": result["code"], "redirect_uri": redirect_uri,
        "code_verifier": verifier, "client_id": client_id,
    }, form=True)
    if status != 200:
        sys.exit("   Token request failed: HTTP %s %s" % (status, tokens))
    access, refresh = tokens["access_token"], tokens.get("refresh_token")
    print("   access_token=%s... expires_in=%s scope=%s" % (access[:14], tokens["expires_in"], tokens["scope"]))

    menu = ("\nChọn thao tác:\n"
            "  1  Gọi MCP list_payment_methods (dữ liệu riêng của khách hàng)\n"
            "  2  Gọi MCP list_my_vouchers\n"
            "  3  Gọi REST GET /ucp/v1/identity/links (sẽ bị từ chối: ngoài scope)\n"
            "  4  Làm mới access token bằng refresh token\n"
            "  5  Thu hồi refresh token (hủy liên kết từ phía nền tảng)\n"
            "  q  Thoát\n> ")
    while True:
        choice = input(menu).strip().lower()
        if choice == "1":
            call_tool(base, access, "list_payment_methods")
        elif choice == "2":
            call_tool(base, access, "list_my_vouchers")
        elif choice == "3":
            status, body, headers = http_json("GET", base + "/ucp/v1/identity/links",
                                              headers={"Authorization": "Bearer " + access})
            print("\n  HTTP %s\n  WWW-Authenticate: %s\n  %s" % (status, headers.get("WWW-Authenticate"),
                                                                 json.dumps(body, ensure_ascii=False)))
        elif choice == "4":
            status, body, _ = http_json("POST", meta["token_endpoint"], {
                "grant_type": "refresh_token", "refresh_token": refresh, "client_id": client_id,
            }, form=True)
            if status == 200:
                # Never print token material: report only non-secret diagnostics.
                print("\n  HTTP %s (access token refreshed; expires_in=%s scope=%s)"
                      % (status, body.get("expires_in"), body.get("scope")))
                access = body["access_token"]
            else:
                print("\n  HTTP %s %s" % (status, {k: body.get(k) for k in ("error", "error_description")}
                                           if isinstance(body, dict) else body))
        elif choice == "5":
            status, body, _ = http_json("POST", meta["revocation_endpoint"], {
                "token": refresh, "token_type_hint": "refresh_token", "client_id": client_id,
            }, form=True)
            print("\n  HTTP %s (liên kết đã bị hủy; access token cũ không còn dùng được)" % status)
        elif choice == "q":
            break


if __name__ == "__main__":
    main()
