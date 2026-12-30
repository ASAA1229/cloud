# ASAA Cloud CLI (`asaa`)

Command-line access to the ASAA Cloud API (requirement DEV-05). Plain Java 21, no third-party dependencies.

## Build

```sh
./mvnw -f cli/pom.xml verify        # Windows: mvnw.cmd -f cli\pom.xml verify
java -jar cli/target/asaa-cli.jar help
```

CI builds the jar on every pull request (artifact `asaa-cli`).

## Authenticate

The CLI uses a **service-account API key** (`asaa_sk_...`). A person with the ADMIN role creates it with
`POST /api/v1/organizations/{organizationId}/service-accounts/{id}/keys`. The secret is shown only once.

```sh
export ASAA_API_URL=https://api.example.test     # http:// is accepted only for localhost
export ASAA_API_KEY=asaa_sk_...                   # or: --api-key-file PATH
```

The key is never accepted as a command-line argument, because it would end up in shell history and process lists.
The CLI sends it only to `ASAA_API_URL`, does not follow redirects, and polls operations only on that same origin.

## Examples

```sh
asaa whoami
asaa projects create --org acme --slug web --name "Web"
asaa types list
asaa resources create --org acme --project web --type storage.bucket --name assets --set versioning=true --wait
asaa -o json resources list --org acme --project web
asaa resources delete --org acme --project web <resource-id> --wait
```

`--org` and `--project` take a slug or an id. `ASAA_ORG` and `ASAA_PROJECT` set defaults.
`resources create` prints its Idempotency-Key. Pass it again with `--idempotency-key` to retry without creating a duplicate.

Exit codes: `0` success, `1` API or operation failure, `2` usage error, `3` not authenticated, `4` API unreachable.

Machines and networks come from the local simulator (`simulated: true`) unless the server operator connected Oracle Cloud. The `provider` column names where each resource lives.
