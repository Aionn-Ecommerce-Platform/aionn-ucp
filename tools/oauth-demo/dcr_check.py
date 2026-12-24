#!/usr/bin/env python3
"""
Headless end-to-end check of Dynamic Client Registration (RFC 7591) + identity linking
against a running stack: discover -> register a public client -> consent -> code exchange ->
MCP call as the linked customer -> list links -> revoke -> token rejected.

Usage: python dcr_check.py [--base-url http://localhost:8080] [--email ...] [--password ...]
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


s, meta, _ = call("GET", "/.well-known/oauth-authorization-server")
register_url = (meta or {}).get("registration_endpoint", "") if isinstance(meta, dict) else ""
if not check("AS metadata advertises registration_endpoint", s == 200 and register_url.endswith("/ucp/oauth2/register"),
             register_url or meta):
    sys.exit(1)

# --- negative registrations -------------------------------------------------
s, b, _ = call("POST", "/ucp/oauth2/register", {"client_name": "no redirects"})
check("missing redirect_uris -> invalid_redirect_uri", s == 400 and (b or {}).get("error") == "invalid_redirect_uri", b)

s, b, _ = call("POST", "/ucp/oauth2/register", {"redirect_uris": ["http://evil.example/cb"]})
check("plain-http non-loopback redirect -> invalid_redirect_uri",
      s == 400 and (b or {}).get("error") == "invalid_redirect_uri", b)

s, b, _ = call("POST", "/ucp/oauth2/register", {
    "redirect_uris": ["https://client.example/cb"], "scope": "dev.ucp.shopping.order:manage"})
check("unsupported scope -> invalid_client_metadata",
      s == 400 and (b or {}).get("error") == "invalid_client_metadata", b)

# --- public client registration (what Gemini / Claude / CLI do) --------------
redirect = "http://127.0.0.1:50998/callback"
client_name = "DCR Test Client"
scope = "dev.ucp.shopping.checkout:manage dev.ucp.shopping.order:read"
s, reg, h = call("POST", "/ucp/oauth2/register", {
    "client_name": client_name,
    "redirect_uris": [redirect],
    "grant_types": ["authorization_code", "refresh_token"],
    "response_types": ["code"],
    "token_endpoint_auth_method": "none",
    "scope": scope,
})
client_id = (reg or {}).get("client_id", "") if isinstance(reg, dict) else ""
check("public client registered -> 201 + client_id, no secret",
      s == 201 and client_id.startswith("ucpdcr_") and "client_secret" not in (reg or {})
      and reg.get("token_endpoint_auth_method") == "none", {"status": s, "body": reg})

# --- confidential client registration returns a one-time secret --------------
s, conf, _ = call("POST", "/ucp/oauth2/register", {
    "client_name": "DCR Confidential Client",
    "redirect_uris": ["https://client.example/cb"],
    "token_endpoint_auth_method": "client_secret_post",
})
check("confidential client registered -> 201 + client_secret + expiry 0",
      s == 201 and str((conf or {}).get("client_secret", "")).startswith("ucpcs_")
      and conf.get("client_secret_expires_at") == 0, {"status": s, "client_id": (conf or {}).get("client_id")})

# --- authorize / consent -----------------------------------------------------
verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
params = {"response_type": "code", "client_id": client_id, "redirect_uri": redirect,
          "scope": scope, "state": "dcr-st-1", "code_challenge": challenge, "code_challenge_method": "S256"}

s, b, _ = call("GET", "/ucp/oauth2/consent?" + urllib.parse.urlencode(params))
check("consent info shows the registered client name",
      s == 200 and isinstance(b, dict) and b.get("client_name") == client_name
      and [x.get("scope") for x in b.get("scopes", [])] == scope.split(), b)

s, b, _ = call("POST", "/api/v1/auth/login", {"identity": args.email, "password": args.password})
buyer = (b or {}).get("data", {}).get("accessToken") if isinstance(b, dict) else None
if not check("buyer login", s == 200 and buyer, s):
    sys.exit(1)
auth = {"Authorization": "Bearer " + buyer}

s, b, _ = call("POST", "/ucp/oauth2/consent", dict(params, decision="approve"), auth)
target = (b or {}).get("redirect_to", "") if isinstance(b, dict) else ""
q = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(target).query))
check("consent approve -> code + state + iss", s == 200 and q.get("code") and q.get("state") == "dcr-st-1"
      and q.get("iss") == BASE, target[:120])

s, tok, _ = call("POST", "/ucp/oauth2/token", {
    "grant_type": "authorization_code", "code": q.get("code", ""), "redirect_uri": redirect,
    "code_verifier": verifier, "client_id": client_id}, form=True)
access = (tok or {}).get("access_token", "") if isinstance(tok, dict) else ""
check("code exchange -> access + refresh token (public client, no secret)",
      s == 200 and access.startswith("ucpat_") and (tok or {}).get("refresh_token", "").startswith("ucprt_"),
      {k: v for k, v in (tok or {}).items() if k in ("scope", "expires_in", "error", "error_description")}
      if isinstance(tok, dict) else tok)

# wrong PKCE / replay still rejected for dynamically registered clients
s, b, _ = call("POST", "/ucp/oauth2/token", {
    "grant_type": "authorization_code", "code": q.get("code", ""), "redirect_uri": redirect,
    "code_verifier": verifier, "client_id": client_id}, form=True)
check("code replay rejected", s == 400 and isinstance(b, dict) and b.get("error") == "invalid_grant", b)

# --- MCP calls with the OAuth token -----------------------------------------
rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "list_payment_methods", "arguments": {}}}
s, b, _ = call("POST", "/ucp/mcp", rpc, {"Authorization": "Bearer " + access})
is_error = isinstance(b, dict) and (b.get("error") or (b.get("result") or {}).get("isError"))
check("MCP list_payment_methods as linked customer", s == 200 and not is_error, json.dumps(b)[:200])

rpc_cart = {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
            "params": {"name": "create_cart", "arguments": {"line_items": []}}}
s, b, h = call("POST", "/ucp/mcp", rpc_cart, {"Authorization": "Bearer " + access})
challenge = h.get("WWW-Authenticate", "")
check("MCP create_cart outside granted scopes -> 403 challenge with required scope",
      s == 403 and "insufficient_scope" in challenge
      and 'scope="dev.ucp.shopping.cart:manage"' in challenge and "resource_metadata=" in challenge,
      f"{s} {challenge}")

# --- customer link management ------------------------------------------------
s, links, _ = call("GET", "/ucp/v1/identity/links", headers=auth)
mine = [l for l in (links or []) if isinstance(links, list)
        and (l.get("metadata") or {}).get("client_id") == client_id
        and (l.get("metadata") or {}).get("client_name") == client_name
        and l.get("status") == "ACTIVE"]
check("buyer lists the dynamic client link (ACTIVE, named)", s == 200 and len(mine) == 1,
      json.dumps(mine)[:200])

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
