# Aionn Stripe Tokenizer Payment Handler

Handler name: `vn.id.tuantranpro.api.stripe_tokenizer`

This payment handler lets a UCP platform or AI agent pay an Aionn checkout with a
Stripe PaymentMethod token acquired from Stripe directly. The platform never sends
raw card details to Aionn.

## Discovery config

The business advertises the handler in `/.well-known/ucp` under
`ucp.payment_handlers["vn.id.tuantranpro.api.stripe_tokenizer"]` with:

- `id`: `stripe_tokenizer`
- `version`: pinned UCP version
- `spec`: this document
- `schema`: `https://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.json`
- `available_instruments`: `[{ "type": "card" }]`
- `config`: `{ "provider": "stripe", "environment": "...", "credential_type": "stripe_payment_method", "handler_id": "stripe_tokenizer" }`

## Instrument acquisition

The platform creates a Stripe test PaymentMethod token (`pm_...`) with Stripe's
API or Stripe.js using the business's configured Stripe account. In test mode a
Stripe test PaymentMethod token may be used.

## Completion

Submit the selected instrument in the checkout complete request:

```json
{
  "payment": {
    "instruments": [
      {
        "id": "instr_1",
        "handler_id": "stripe_tokenizer",
        "type": "card",
        "selected": true,
        "credential": {
          "type": "stripe_payment_method",
          "token": "pm_..."
        }
      }
    ]
  }
}
```

The credential is forwarded once to Aionn's backend payment service to confirm a
Stripe PaymentIntent. It is never echoed in responses, errors, logs, or persisted
checkout session state.
