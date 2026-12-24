#!/usr/bin/env python3
"""
Headless end-to-end check of identity linking against the local stack:
buyer login -> consent (approve) -> code exchange with PKCE -> MCP call as the customer ->
customer lists links -> customer revokes the link -> the access token is rejected.

Usage: python e2e_check.py [--base-url http://localhost:8080] [--email ...] [--password ...]
Defaults are the local demo buyer created by infra/scripts/seed-demo.ps1.
"""
import argparse
import base64
import hashlib
import json
import secrets
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid

ap = argparse.ArgumentParser()
ap.add_argument("--base-url", default="http://localhost:8080")
ap.add_argument("--email", default="buyer_001@example.test")
ap.add_argument("--password", default="P@sswd123.")
args = ap.parse_args()
BASE = args.base_url.rstrip("/")


def call(method, path, body=None, headers=None, form=False):
    headers = dict(headers or {})
    data = None
    if body is not None:
        if form:
            data = urllib.parse.urlencode(body).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=40) as r:
            raw = r.read().decode()
            return r.status, (json.loads(raw) if raw else None), dict(r.headers)
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            return e.code, json.loads(raw), dict(e.headers)
        except ValueError:
            return e.code, raw, dict(e.headers)


ok = True


def check(name, cond, detail=""):
    global ok
    ok &= bool(cond)
    print(("PASS " if cond else "FAIL ") + name + ("  | " + str(detail)[:220] if detail else ""))
    return cond


s, b, _ = call("POST", "/api/v1/auth/login", {"identity": args.email, "password": args.password})
buyer = (b or {}).get("data", {}).get("accessToken") if isinstance(b, dict) else None
if not check("buyer login", s == 200 and buyer, s):
    sys.exit(1)
auth = {"Authorization": "Bearer " + buyer}

verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
redirect = "http://127.0.0.1:50999/callback"
params = {"response_type": "code", "client_id": "demo-ai-assistant", "redirect_uri": redirect,
          "scope": "dev.ucp.shopping.checkout:manage dev.ucp.shopping.order:read", "state": "st-1",
          "code_challenge": challenge, "code_challenge_method": "S256"}

s, b, _ = call("POST", "/ucp/oauth2/consent", dict(params, decision="approve"), auth)
target = (b or {}).get("redirect_to", "") if isinstance(b, dict) else ""
q = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(target).query))
check("consent approve -> code + state + iss", s == 200 and q.get("code") and q.get("state") == "st-1"
      and q.get("iss") == BASE, target[:120])

s, tok, _ = call("POST", "/ucp/oauth2/token", {"grant_type": "authorization_code", "code": q.get("code", ""),
                                                "redirect_uri": redirect, "code_verifier": verifier,
                                                "client_id": "demo-ai-assistant"}, form=True)
access = (tok or {}).get("access_token", "") if isinstance(tok, dict) else ""
check("code exchange -> access + refresh token", s == 200 and access.startswith("ucpat_")
      and tok.get("refresh_token", "").startswith("ucprt_"),
      {k: tok.get(k) for k in ("token_type", "expires_in", "scope")} if isinstance(tok, dict) else tok)

s, tok2, _ = call("POST", "/ucp/oauth2/token", {"grant_type": "authorization_code", "code": q.get("code", ""),
                                                 "redirect_uri": redirect, "code_verifier": verifier,
                                                 "client_id": "demo-ai-assistant"}, form=True)
check("code replay rejected", s == 400 and isinstance(tok2, dict) and tok2.get("error") == "invalid_grant", tok2)

rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "list_payment_methods", "arguments": {}}}
s, b, _ = call("POST", "/ucp/mcp", rpc, {"Authorization": "Bearer " + access})
is_error = isinstance(b, dict) and (b.get("error") or (b.get("result") or {}).get("isError"))
check("MCP list_payment_methods as linked customer", s == 200 and not is_error, json.dumps(b)[:200])

rpc_cart = dict(rpc, params={"name": "create_cart", "arguments": {}})
s, b, h = call("POST", "/ucp/mcp", rpc_cart, {"Authorization": "Bearer " + access})
challenge = h.get("WWW-Authenticate", "")
check("MCP create_cart outside granted scopes -> 403 challenge with required scope",
      s == 403 and "insufficient_scope" in challenge
      and 'scope="dev.ucp.shopping.cart:manage"' in challenge and "resource_metadata=" in challenge,
      f"{s} {challenge}")

s, b, h = call("GET", "/ucp/v1/identity/links", headers={"Authorization": "Bearer " + access})
check("token cannot manage links (403 insufficient_scope)", s == 403, h.get("WWW-Authenticate", ""))

s, links, _ = call("GET", "/ucp/v1/identity/links", headers=auth)
mine = [l for l in (links or []) if isinstance(links, list) and l.get("metadata", {}).get("client_id") == "demo-ai-assistant"
        and l.get("status") == "ACTIVE"]
check("buyer lists links (OAuth link ACTIVE)", s == 200 and len(mine) == 1, s)

if mine:
    link = mine[0]
    path = "/ucp/v1/identity/links/%s/%s" % (urllib.parse.quote(link["platformId"], safe=""),
                                             urllib.parse.quote(link["platformSubject"], safe=""))
    s, b, _ = call("DELETE", path, headers=dict(auth, **{"Idempotency-Key": str(uuid.uuid4()),
                                                          "Content-Type": "application/json"}))
    check("buyer revokes the link", s == 204, b)

s, b, h = call("POST", "/ucp/mcp", rpc, {"Authorization": "Bearer " + access})
check("revoked link -> token rejected (401 identity_required)", s == 401 and "identity_required" in json.dumps(b),
      h.get("WWW-Authenticate", ""))

print("\nALL PASS" if ok else "\nSOME CHECKS FAILED")
sys.exit(0 if ok else 1)
