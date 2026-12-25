#!/usr/bin/env python3
"""Shared helpers for the headless OAuth identity-linking checks (stdlib only)."""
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

SCOPE = "dev.ucp.shopping.checkout:manage dev.ucp.shopping.order:read"


def parse_args():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--email", default="buyer_001@example.test")
    parser.add_argument("--password", default="P@sswd123.")
    args = parser.parse_args()
    return args.base_url.rstrip("/"), args.email, args.password


class Checker:
    """Prints PASS/FAIL lines and tracks the overall outcome."""

    def __init__(self):
        self.ok = True

    def check(self, name, cond, detail=""):
        self.ok &= bool(cond)
        print(("PASS " if cond else "FAIL ") + name + ("  | " + str(detail)[:220] if detail else ""))
        return bool(cond)

    def finish(self):
        print("\nALL PASS" if self.ok else "\nSOME CHECKS FAILED")
        return 0 if self.ok else 1


def call(base, method, path, body=None, headers=None, form=False):
    headers = dict(headers or {})
    data = None
    if body is not None:
        if form:
            data = urllib.parse.urlencode(body).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
    req = urllib.request.Request(base.rstrip("/") + path, data=data, headers=headers, method=method)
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


def buyer_headers(base, email, password, checker):
    status, body, _ = call(base, "POST", "/api/v1/auth/login", {"identity": email, "password": password})
    token = (body or {}).get("data", {}).get("accessToken") if isinstance(body, dict) else None
    if not checker.check("buyer login", status == 200 and token, status):
        sys.exit(1)
    return {"Authorization": "Bearer " + token}


def authorize_params(client_id, redirect, scope, state):
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    params = {"response_type": "code", "client_id": client_id, "redirect_uri": redirect,
              "scope": scope, "state": state, "code_challenge": challenge, "code_challenge_method": "S256"}
    return params, verifier


def approve_consent(base, auth, params, checker):
    status, body, _ = call(base, "POST", "/ucp/oauth2/consent", dict(params, decision="approve"), auth)
    target = (body or {}).get("redirect_to", "") if isinstance(body, dict) else ""
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(target).query))
    checker.check("consent approve -> code + state + iss",
                  status == 200 and query.get("code") and query.get("state") == params["state"]
                  and query.get("iss") == base, target[:120])
    return query.get("code", "")


def exchange_code(base, client_id, code, redirect, verifier, checker):
    form = {"grant_type": "authorization_code", "code": code, "redirect_uri": redirect,
            "code_verifier": verifier, "client_id": client_id}
    status, tok, _ = call(base, "POST", "/ucp/oauth2/token", form, form=True)
    access = (tok or {}).get("access_token", "") if isinstance(tok, dict) else ""
    checker.check("code exchange -> access + refresh token",
                  status == 200 and access.startswith("ucpat_")
                  and tok.get("refresh_token", "").startswith("ucprt_"),
                  {k: tok.get(k) for k in ("token_type", "expires_in", "scope")} if isinstance(tok, dict) else tok)
    status, body, _ = call(base, "POST", "/ucp/oauth2/token", form, form=True)
    checker.check("code replay rejected",
                  status == 400 and isinstance(body, dict) and body.get("error") == "invalid_grant", body)
    return access


def check_mcp_tools(base, access, checker):
    """Calls an in-scope tool and an out-of-scope tool; returns the in-scope JSON-RPC request."""
    rpc = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
           "params": {"name": "list_payment_methods", "arguments": {}}}
    status, body, _ = call(base, "POST", "/ucp/mcp", rpc, {"Authorization": "Bearer " + access})
    result = body.get("result") if isinstance(body, dict) else None
    is_error = not isinstance(result, dict) or bool(body.get("error")) or bool(result.get("isError"))
    payload = result.get("structuredContent") if isinstance(result, dict) else None
    if not isinstance(payload, dict):
        try:
            content = (result.get("content") or [{}])[0] if isinstance(result, dict) else {}
            payload = json.loads(content.get("text", "{}"))
        except (ValueError, AttributeError, IndexError):
            payload = {}
    valid_response = (isinstance(body, dict) and body.get("jsonrpc") == "2.0" and body.get("id") == 1
                      and isinstance(payload, dict) and isinstance(payload.get("payment_methods"), list))
    checker.check("MCP list_payment_methods as linked customer", status == 200 and not is_error and valid_response,
                  json.dumps(body)[:200])

    # UCP tools carry the platform profile in meta (checkout/mcp.md); the scope check runs after
    # the binding checks, so a request without it would be rejected as malformed before the scope.
    rpc_cart = {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
                "params": {"name": "create_cart", "arguments": {
                    "line_items": [],
                    "meta": {"ucp-agent": {"profile": "https://agent.example/.well-known/ucp"}}}}}
    status, body, headers = call(base, "POST", "/ucp/mcp", rpc_cart, {"Authorization": "Bearer " + access})
    challenge = next((v for k, v in headers.items() if k.lower() == "www-authenticate"), "")
    checker.check("MCP create_cart outside granted scopes -> 403 challenge with required scope",
                  status == 403 and "insufficient_scope" in challenge
                  and 'scope="dev.ucp.shopping.cart:manage"' in challenge and "resource_metadata=" in challenge,
                  f"{status} {challenge}")
    return rpc


def revoke_and_verify(base, access, auth, link, rpc, checker):
    path = "/ucp/v1/identity/links/%s/%s" % (urllib.parse.quote(link["platformId"], safe=""),
                                             urllib.parse.quote(link["platformSubject"], safe=""))
    status, body, _ = call(base, "DELETE", path, headers=dict(auth, **{
        "Idempotency-Key": str(uuid.uuid4()), "Content-Type": "application/json"}))
    checker.check("buyer revokes the link", status == 204, body)

    status, body, headers = call(base, "POST", "/ucp/mcp", rpc, {"Authorization": "Bearer " + access})
    www_auth = next((v for k, v in headers.items() if k.lower() == "www-authenticate"), "")
    checker.check("revoked link -> token rejected (401 identity_required)",
                  status == 401 and "identity_required" in json.dumps(body), www_auth)
