#!/usr/bin/env python3
"""
Headless end-to-end check of identity linking against the local stack:
buyer login -> consent (approve) -> code exchange with PKCE -> MCP call as the customer ->
customer lists links -> customer revokes the link -> the access token is rejected.

Usage: python e2e_check.py [--base-url http://localhost:8080] [--email ...] [--password ...]
Defaults are the local demo buyer created by infra/scripts/seed-demo.ps1.
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from oauth_demo_lib import (SCOPE, Checker, approve_consent, authorize_params, buyer_headers,  # noqa: E402
                            call, check_mcp_tools, exchange_code, parse_args, revoke_and_verify)

BASE, EMAIL, PASSWORD = parse_args()
CHECKS = Checker()

params, verifier = authorize_params("demo-ai-assistant", "http://127.0.0.1:50999/callback", SCOPE, "st-1")
auth = buyer_headers(BASE, EMAIL, PASSWORD, CHECKS)
code = approve_consent(BASE, auth, params, CHECKS)
access = exchange_code(BASE, "demo-ai-assistant", code, params["redirect_uri"], verifier, CHECKS)
rpc = check_mcp_tools(BASE, access, CHECKS)

status, body, headers = call(BASE, "GET", "/ucp/v1/identity/links",
                             headers={"Authorization": "Bearer " + access})
CHECKS.check("token cannot manage links (403 insufficient_scope)", status == 403,
             headers.get("WWW-Authenticate", ""))

status, links, _ = call(BASE, "GET", "/ucp/v1/identity/links", headers=auth)
mine = [link for link in (links or []) if isinstance(links, list)
        and link.get("metadata", {}).get("client_id") == "demo-ai-assistant"
        and link.get("status") == "ACTIVE"]
CHECKS.check("buyer lists links (OAuth link ACTIVE)", status == 200 and len(mine) == 1, status)
if mine:
    revoke_and_verify(BASE, access, auth, mine[0], rpc, CHECKS)

sys.exit(CHECKS.finish())
