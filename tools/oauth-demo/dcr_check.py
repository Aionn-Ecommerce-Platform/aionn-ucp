#!/usr/bin/env python3
"""
Headless end-to-end check of Dynamic Client Registration (RFC 7591) + identity linking
against a running stack: discover -> register a public client -> consent -> code exchange ->
MCP call as the linked customer -> list links -> revoke -> token rejected.

Usage: python dcr_check.py [--base-url http://localhost:8080] [--email ...] [--password ...]
Defaults are the local demo buyer created by infra/scripts/seed-demo.ps1.
"""
import os
import sys
import urllib.parse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from oauth_demo_lib import (SCOPE, Checker, approve_consent, authorize_params, buyer_headers,  # noqa: E402
                            call, check_mcp_tools, exchange_code, parse_args, revoke_and_verify)

BASE, EMAIL, PASSWORD = parse_args()
CHECKS = Checker()

status, meta, _ = call(BASE, "GET", "/.well-known/oauth-authorization-server")
register_url = (meta or {}).get("registration_endpoint", "") if isinstance(meta, dict) else ""
if not CHECKS.check("AS metadata advertises registration_endpoint",
                    status == 200 and register_url.endswith("/ucp/oauth2/register"), register_url or meta):
    sys.exit(1)

# --- negative registrations -------------------------------------------------
for label, payload, error in (
        ("missing redirect_uris", {"client_name": "no redirects"}, "invalid_redirect_uri"),
        ("plain-http non-loopback redirect", {"redirect_uris": ["http://evil.example/cb"]},
         "invalid_redirect_uri"),
        ("unsupported scope", {"redirect_uris": ["https://client.example/cb"],
                               "scope": "dev.ucp.shopping.order:manage"}, "invalid_client_metadata")):
    status, body, _ = call(BASE, "POST", "/ucp/oauth2/register", payload)
    CHECKS.check(f"{label} -> {error}", status == 400 and (body or {}).get("error") == error, body)

# --- public client registration (what Gemini / Claude / CLI do) --------------
redirect = "http://127.0.0.1:50998/callback"
client_name = "DCR Test Client"
status, reg, _ = call(BASE, "POST", "/ucp/oauth2/register", {
    "client_name": client_name,
    "redirect_uris": [redirect],
    "grant_types": ["authorization_code", "refresh_token"],
    "response_types": ["code"],
    "token_endpoint_auth_method": "none",
    "scope": SCOPE,
})
client_id = (reg or {}).get("client_id", "") if isinstance(reg, dict) else ""
CHECKS.check("public client registered -> 201 + client_id, no secret",
             status == 201 and client_id.startswith("ucpdcr_") and "client_secret" not in (reg or {})
             and reg.get("token_endpoint_auth_method") == "none", {"status": status, "body": reg})

# --- confidential client registration returns a one-time secret --------------
status, conf, _ = call(BASE, "POST", "/ucp/oauth2/register", {
    "client_name": "DCR Confidential Client",
    "redirect_uris": ["https://client.example/cb"],
    "token_endpoint_auth_method": "client_secret_post",
})
CHECKS.check("confidential client registered -> 201 + client_secret + expiry 0",
             status == 201 and str((conf or {}).get("client_secret", "")).startswith("ucpcs_")
             and conf.get("client_secret_expires_at") == 0,
             {"status": status, "client_id": (conf or {}).get("client_id")})

# --- authorize / consent / token / MCP ---------------------------------------
params, verifier = authorize_params(client_id, redirect, SCOPE, "dcr-st-1")
status, info, _ = call(BASE, "GET", "/ucp/oauth2/consent?" + urllib.parse.urlencode(params))
CHECKS.check("consent info shows the registered client name",
             status == 200 and isinstance(info, dict) and info.get("client_name") == client_name
             and [x.get("scope") for x in info.get("scopes", [])] == SCOPE.split(), info)

auth = buyer_headers(BASE, EMAIL, PASSWORD, CHECKS)
code = approve_consent(BASE, auth, params, CHECKS)
access = exchange_code(BASE, client_id, code, redirect, verifier, CHECKS)
rpc = check_mcp_tools(BASE, access, CHECKS)

status, links, _ = call(BASE, "GET", "/ucp/v1/identity/links", headers=auth)
mine = [link for link in (links or []) if isinstance(links, list)
        and (link.get("metadata") or {}).get("client_id") == client_id
        and (link.get("metadata") or {}).get("client_name") == client_name
        and link.get("status") == "ACTIVE"]
CHECKS.check("buyer lists the dynamic client link (ACTIVE, named)", status == 200 and len(mine) == 1,
             str(mine)[:200])
if mine:
    revoke_and_verify(BASE, access, auth, mine[0], rpc, CHECKS)

sys.exit(CHECKS.finish())
