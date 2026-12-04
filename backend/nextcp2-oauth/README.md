# nextcp2 OAuth

This Maven module builds a Spring Authorization Server for the nextcp2 MCP endpoint. Run it as a separate process or as a container on the gateway's Docker network. Configure the gateway to validate the access token's issuer, audience and `nextcp2.read` scope and to expose the selected MCP tools. See the [gateway and ChatGPT setup](https://sf666.github.io/nextcp2/integration/mcp/).

## Build and deploy

1. From the repository root, run `mvn -f backend/pom.xml -pl nextcp2-oauth package` using Java 25 and Maven 3.9.
2. Copy the generated `target/nextcp2-oauth.jar` to a deployment directory outside the Git checkout. For Docker, also copy `compose.yaml`.
3. Keep `data/` writable by the service account (UID 1000 in Docker) and set permissions on `credentials.env` to `0600`. Both launch methods use the following values.

   | Variable | Value |
   | --- | --- |
   | `NEXTCP2_OAUTH_ISSUER` | Public HTTPS base URL ending in `/nextcp2-oauth` |
   | `NEXTCP2_OAUTH_RESOURCE` | Public HTTPS URL of the nextcp2 MCP endpoint |
   | `NEXTCP2_DB_PASSWORD` | Password for the local H2 database |
   | `NEXTCP2_LOGIN_USERNAME` | Optional browser username. Defaults to `nextcp2`. |
   | `NEXTCP2_LOGIN_PASSWORD` | Password for the browser sign-in user |
   | `NEXTCP2_OAUTH_CLIENT_SECRET` | Secret for the OAuth client `nextcp2-chatgpt` |
   | `NEXTCP2_OAUTH_CALLBACK` | Optional exact ChatGPT redirect URI. Defaults to `https://chatgpt.com/connector_platform_oauth_redirect`. |
   | `NEXTCP2_OAUTH_UI_ORIGIN` | Required when nextCP/2's browser UI uses a different origin from the OAuth issuer. Include the scheme and any non-default port. |

4. Start the service from the deployment directory.

   For Docker, set `NEXTCP2_OAUTH_NETWORK` in the Compose environment to your gateway's Docker network and run `docker compose up -d`.

   For a standalone JAR, keep the same `credentials.env` file with unquoted `KEY=value` entries. The command below assumes the gateway runs on the same host.

   ```bash
   mkdir -p data
   java -jar nextcp2-oauth.jar \
     '--spring.config.additional-location=file:./credentials.env[.properties]' \
     --server.address=127.0.0.1 --nextcp2.data-dir=./data
   ```

Back up the private deployment files. The H2 database in `data/` stores OAuth grants and refresh tokens. `data/signing.jwk` holds the signing key.

## Manage credentials in the UI

Set `NEXTCP2_OAUTH_ISSUER` on the nextCP/2 process so its **AI Configuration** section can open the OAuth credentials editor. Route `/nextcp2-oauth/admin/credentials` to the OAuth service. The UI displays the username and saves changes after verifying the current password. Managed values take effect immediately and persist in the existing OAuth database. For an existing Docker deployment, keep the same `data/` volume and `credentials.env` file.

## Verify and roll back

- Check the service is running and fetch `/.well-known/oauth-authorization-server/nextcp2-oauth` on the public host. Check the issuer, PKCE support and advertised scopes `nextcp2.read` and `offline_access`.
- Submit an MCP request without credentials. It should return HTTP 401 with OAuth discovery metadata. Then sign in and check the permitted tool list.
- For an application rollback, restore the previous JAR and deployment configuration, then restart the service. In Docker, use `docker compose up -d --force-recreate`. Preserve `data/` and `credentials.env` to keep the signing key and existing grants.
