# nextcp2 OAuth

This Maven module builds a Spring Authorization Server for the nextcp2 MCP endpoint. Deploy it as a separate container on the gateway's Docker network. Configure the gateway to validate the access token's issuer, audience and `nextcp2.read` scope and to expose the selected MCP tools.

## Build and deploy

1. From the repository root, run `mvn -f backend/pom.xml -pl nextcp2-oauth package` using Java 25 and Maven 3.9.
2. Copy `compose.yaml` and the generated `target/nextcp2-oauth.jar` to the deployment directory outside the Git checkout. On Prod this is `/lake/docker/nextcp2/nextcp2-oauth`.
3. Keep `data/` writable by the container's UID 1000 and set the permissions on `credentials.env` to `0600`. Configure the following values in `credentials.env`.

   | Variable | Value |
   | --- | --- |
   | `NEXTCP2_OAUTH_ISSUER` | Public HTTPS base URL ending in `/nextcp2-oauth` |
   | `NEXTCP2_OAUTH_RESOURCE` | Public HTTPS URL of the nextcp2 MCP endpoint |
   | `NEXTCP2_DB_PASSWORD` | Password for the local H2 database |
   | `NEXTCP2_LOGIN_PASSWORD` | Browser password for the user `nextcp2` |
   | `NEXTCP2_OAUTH_CLIENT_SECRET` | Secret for the OAuth client `nextcp2-chatgpt` |
   | `NEXTCP2_OAUTH_CALLBACK` | Optional exact ChatGPT redirect URI. Defaults to `https://chatgpt.com/connector_platform_oauth_redirect`. |

4. Run `docker compose up -d` from the deployment directory. Set `NEXTCP2_OAUTH_NETWORK` in the Compose environment if the gateway uses a network other than `mail-mcp_default`.

Back up the private deployment files. The H2 database in `data/` stores OAuth grants and refresh tokens. `data/signing.jwk` holds the signing key.

## Verify and roll back

- Run `docker compose ps` and fetch `/.well-known/oauth-authorization-server/nextcp2-oauth` on the public host. Check the reported issuer and PKCE support.
- Submit an MCP request without credentials. It should return HTTP 401 with OAuth discovery metadata. Then sign in and check the permitted tool list.
- For an application rollback, restore the previous JAR and deployment configuration, then run `docker compose up -d --force-recreate`. Preserve `data/` and `credentials.env` to keep the signing key and existing grants.
