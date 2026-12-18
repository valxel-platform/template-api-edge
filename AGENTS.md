# Working on this repo

Built from the Valxel template for the product's public API edge (Java 21, Spring Cloud Gateway). README.md
explains the design; this file is what to know before changing it.

## Commands

```bash
./gradlew test    # integration tests start Redis in a container (needs Docker)
./gradlew check
```

Run them before you call a change done.

## Where a change goes

| To change | Edit |
| --- | --- |
| Which calls the public API offers, and the scope each needs | a route in `src/main/resources/application.yaml`, with `metadata.scope` |
| Plans and their quotas | `app.edge.plans` in `application.yaml`; counting in `Quota.java` |
| What a call must pass | `Admission.java` |
| Who may call at all (token checks) | `EdgeSecurity.java` |
| Usage for billing | `UsageMeter.java` |
| What the image is checked against | `conformance.yaml` |

## Conventions

- Every route names its scope; a route without one refuses everyone. Never add a route that skips the token.
- Partners authenticate with the realm's client credentials; the edge stores no keys or secrets.
- The partner's token goes on as it is, and cookies never do. Services check it again.
- Refusals are audited (`EdgeAudit`, ids only). Never log tokens, URLs with query strings, or bodies.
- Usage events carry ids and counts only.

## Don't edit

- `.github/workflows/security.yml` and `.github/scripts/`: managed by the platform.
- `contracts/`: copies of the platform's shared contracts.
