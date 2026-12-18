# API edge template (Spring Cloud Gateway, reactive)

The product's public API: the one component partners' systems call. It checks who is calling, what
they may call and how much, records usage for billing, and passes the call to the product's services.

```
Partner ──(token from the realm, client credentials)──> edge /v1/** ──(same token)──> services /api/v1/**
                                                          │
                                 scope per route, quota per plan (Redis), usage per minute (Kafka)
```

| Concern | How |
| --- | --- |
| Partners | Each partner is a confidential client of the product's Keycloak realm. It swaps its ID and secret for a short-lived token (client-credentials grant) and sends it as a bearer token. The token must come from the realm (`EDGE_ISSUER`), be current, and be issued for the public API (`EDGE_AUDIENCE`). There are no API keys to store, rotate or leak here: Keycloak holds the secret, and rotating it is Keycloak's. |
| What they may call | Each route names in its `metadata.scope` the scope its calls need: a Keycloak client scope granted to the partner's client. A route that names none refuses everyone (403). |
| How much | The partner's plan comes from the token's `plan` claim (a client attribute mapped into tokens), else `app.edge.default-plan`. Each plan has calls per minute and per day (`app.edge.plans`), counted per partner in Redis across replicas. Over either limit: 429 with `Retry-After`. Calls carry `X-RateLimit-Limit` and `X-RateLimit-Remaining`. An unknown plan is refused (403). If Redis is down, calls go through (logged): a quota protects capacity, while access is the token's and scope's job. |
| Usage | Each partner's calls per plan, route and status class (2xx, 4xx, 5xx), refusals included. Published once a minute as `valxel.api.usage.recorded.v1` CloudEvents keyed by client (`EDGE_USAGE_TOPIC`), on the audit trail's Kafka: ids and counts only. A replica that dies loses at most a minute's counts. |
| On to the services | The partner's token as it is (the realm adds the services' audiences to partners' tokens). Cookies never go through. `/v1/...` outside becomes the service's `/api/v1/...`. Each service checks the token again and applies its own permissions and tenant (VX-17). |
| Records | Every refusal (401, 403, 429) goes to the product's audit trail (`valxel.audit.v1`, `api.refused`): the partner's client and the route, never the URL or token. The services audit what accepted calls do. |
| Resilience | A slow or stuck service never ties up the edge: connect within 2 s, answer within 30 s (`EDGE_CONNECT_TIMEOUT_MS`, `EDGE_RESPONSE_TIMEOUT`). |

## Setting up a partner (the product's realm)

1. A confidential client per partner, with only the client-credentials grant (service account on).
2. An audience mapper adding the public API's client (`EDGE_AUDIENCE`) and the services' audiences.
3. The client scopes for the routes it may call, as default scopes.
4. A `plan` attribute, mapped into its tokens as the `plan` claim.

## Configuration

`EDGE_ISSUER`, `EDGE_AUDIENCE`, `API_URL` (one per service, with its route), `EDGE_API_SCOPE`,
`REDIS_URL` (`rediss://` outside local work), `EDGE_USAGE_TOPIC`, plans in `application.yaml`, and the
audit trail's `AUDIT_SINK`, `AUDIT_KAFKA_BOOTSTRAP`, `AUDIT_TOPIC`, `PRODUCT`, `ENVIRONMENT`,
`DATA_CLASS` (phi and payments: TLS to Kafka, or the edge refuses to start).

## Develop

```bash
./gradlew test    # integration tests start Redis in a container (needs Docker)
./gradlew check
```

Outbound webhooks to partners are a separate component (template-webhooks), so deliveries never
share the request path.
