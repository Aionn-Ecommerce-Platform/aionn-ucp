#!/usr/bin/env python3
"""Smoke checks for the identity-linking OAuth endpoints through the gateway (no browser needed)."""
import base64
import hashlib
import json
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


opener = urllib.request.build_opener(NoRedirect)


def req(method, path, data=None, headers=None):
    r = urllib.request.Request(BASE + path, data=data, headers=headers or {}, method=method)
    try:
        res = opener.open(r, timeout=20)
        return res.status, dict(res.headers), res.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read().decode()


for _ in range(36):  # gateway may still be starting
    try:
        if req("GET", "/.well-known/oauth-authorization-server")[0] == 200:
            break
    except Exception:
        pass
    time.sleep(5)

ok = True


def check(name, cond, detail=""):
    global ok
    ok &= bool(cond)
    print(("PASS " if cond else "FAIL ") + name + (("  | " + detail) if detail else ""))


s, h, b = req("GET", "/.well-known/oauth-authorization-server")
meta = json.loads(b) if s == 200 else {}
check("AS metadata 200", s == 200, b[:160])
check("issuer + PKCE + iss support", meta.get("issuer") == BASE and meta.get("code_challenge_methods_supported") == ["S256"]
      and meta.get("authorization_response_iss_parameter_supported") is True)
check("AS metadata advertises registration_endpoint",
      meta.get("registration_endpoint") == BASE + "/ucp/oauth2/register", meta.get("registration_endpoint"))

s, h, b = req("GET", "/.well-known/openid-configuration")
check("OIDC discovery alias 200 with same issuer", s == 200 and json.loads(b).get("issuer") == BASE, b[:120])

s, h, b = req("GET", "/.well-known/oauth-protected-resource")
prm = json.loads(b) if s == 200 else {}
check("protected-resource metadata 200", s == 200, b[:160])
# RFC 9728 section 3.1: the root document describes the origin; the MCP endpoint has its own
# path-specific document at /.well-known/oauth-protected-resource/ucp/mcp (checked below).
check("root PRM resource is the origin and points back to the issuer",
      prm.get("resource") == BASE and prm.get("authorization_servers") == [BASE], b[:200])

s, h, b = req("GET", "/.well-known/oauth-protected-resource/ucp/mcp")
check("path-specific PRM 200", s == 200 and json.loads(b).get("resource") == BASE + "/ucp/mcp", b[:160])

s, h, b = req("GET", "/.well-known/ucp")
prof = json.loads(b) if s == 200 else {}
il = (prof.get("ucp", {}).get("capabilities", {}) or prof.get("capabilities", {})).get("dev.ucp.common.identity_linking")
check("profile declares identity_linking config.scopes", bool(il) and "scopes" in il[0].get("config", {}),
      json.dumps(il)[:200] if il else "missing")

verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
q = {"response_type": "code", "client_id": "demo-ai-assistant", "redirect_uri": "http://127.0.0.1:49152/callback",
     "scope": "dev.ucp.shopping.order:read", "state": "abc", "code_challenge": challenge,
     "code_challenge_method": "S256"}
s, h, b = req("GET", "/ucp/oauth2/authorize?" + urllib.parse.urlencode(q))
loc = h.get("Location", "")
check("authorize -> 302 to storefront consent", s == 302 and "/oauth/consent?" in loc, loc[:120])

bad = dict(q, redirect_uri="https://evil.example/cb")
s, h, b = req("GET", "/ucp/oauth2/authorize?" + urllib.parse.urlencode(bad))
check("unregistered redirect_uri is not redirected", s == 400 and "Location" not in h, b[:120])

nopkce = {k: v for k, v in q.items() if not k.startswith("code_challenge")}
s, h, b = req("GET", "/ucp/oauth2/authorize?" + urllib.parse.urlencode(nopkce))
loc = h.get("Location", "")
check("missing PKCE -> error redirect with iss", s == 302 and "error=invalid_request" in loc and "iss=" in loc, loc[:140])

s, h, b = req("GET", "/ucp/oauth2/consent?" + urllib.parse.urlencode(q))
check("consent info", s == 200 and "Demo AI Assistant" in b, b[:160])

s, h, b = req("POST", "/ucp/oauth2/consent", json.dumps(dict(q, decision="approve")).encode(),
              {"Content-Type": "application/json"})
check("consent without login -> 401", s == 401, b[:120])

s, h, b = req("POST", "/ucp/oauth2/token", urllib.parse.urlencode({
    "grant_type": "authorization_code", "code": "nope", "redirect_uri": q["redirect_uri"],
    "code_verifier": verifier, "client_id": "demo-ai-assistant"}).encode(),
              {"Content-Type": "application/x-www-form-urlencoded"})
check("token with bad code -> invalid_grant", s == 400 and "invalid_grant" in b, b[:120])

s, h, b = req("POST", "/ucp/mcp", json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/list"}).encode(),
              {"Content-Type": "application/json"})
challenge = h.get("WWW-Authenticate", "")
check("anonymous MCP call -> 401 with resource_metadata challenge for OAuth discovery",
      s == 401 and challenge.startswith("Bearer realm=\"") and ", resource_metadata=\"" in challenge
      and "/.well-known/oauth-protected-resource" in challenge,
      challenge[:200])

s, h, b = req("POST", "/ucp/mcp", json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/list"}).encode(),
              {"Content-Type": "application/json", "Authorization": "Bearer ucpat_forged"})
check("forged access token -> 401 identity_required + challenge",
      s == 401 and "identity_required" in b and "resource_metadata" in h.get("WWW-Authenticate", ""),
      h.get("WWW-Authenticate", "")[:160])

print("\nALL PASS" if ok else "\nSOME CHECKS FAILED")
sys.exit(0 if ok else 1)
