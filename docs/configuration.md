# Configuration

## Properties Files

### Loading Order

1. **Bundled defaults** (`src/main/resources/drugref.properties`) -- loaded at class init time via `DrugrefProperties` static initializer
2. **External override** (`${user.home}/drugref2.properties`) -- loaded at deployment by `StartUp` listener, overlays the defaults

The external file path is constructed from:
- `DRUGREF_PROPERTIES_PATH` context parameter in `web.xml` (default: `${user.home}/`)
- The servlet context name (default: `drugref2`)
- Result: `${user.home}/drugref2.properties`

If the primary path is not found, `StartUp` falls back to `../../${user.home}/drugref2.properties`.

In the DevContainer, the Dockerfile copies a properties file to `/root/drugref2.properties` and sets `CATALINA_OPTS` with `-Ddrugref_override_properties=/root/drugref2.properties`.

### Configuration Properties

| Property | Description | Default |
|----------|-------------|---------|
| `db_url` | JDBC connection URL | `jdbc:mariadb://127.0.0.1:3306/drugref` |
| `db_user` | Database username | `drugref` |
| `db_password` | Database password | *(empty)* |
| `db_driver` | JDBC driver class | `org.mariadb.jdbc.Driver` |
| `sort_down_mfg_tagged_generics` | Sort manufacturer-tagged generics lower in search | `false` |
| `interaction_base_url` | Medi-Span data server URL | `https://download.oscar-emr.com/ws/rs/accounts` |
| `scheduled_timer` | Medi-Span status poll interval (ms) | `300000` (5 minutes) |
| `licence_key` | Medi-Span license key | (none) |
| `DPD_BASE_URL` | Health Canada DPD download URL; the three archive names are appended to it. Point it at a local mirror to run an update offline. | `https://www.canada.ca/content/dam/hc-sc/documents/services/drug-product-database` |
| `drugref.allowedRemoteAddresses` | Extra client addresses (IP literals or CIDR ranges) allowed to call DrugRef, in addition to loopback. A JVM system property of the same name takes precedence. See [Access control](#access-control). | *(empty: loopback only)* |
| `drugref.adminAllowedRemoteAddresses` | Extra client addresses allowed to call `updateDB` and `getUpdateStatus`, in addition to loopback. A JVM system property of the same name takes precedence. | *(empty: loopback only)* |
| `drugref.sharedSecret` | Optional secret of at least 32 characters. A request carrying it in the `X-DrugRef-Secret` header may call the read-only methods from any address the servlet sees (an external descriptor's address valve, if any, still applies first). Read from this file only, never from a system property. See [Shared secret](#shared-secret). | *(empty: disabled)* |

> **The bundled `db_user` / `db_password` defaults are non-functional placeholders —
> supplying real credentials in the external overlay is REQUIRED.** They name an
> unprivileged account with an empty password, so a deployment without an overlay
> fails to connect rather than falling back to a working database login. That is
> deliberate: the bundled file ships inside the WAR and is published in this source
> tree, so any real credential in it would be a published credential. Earlier
> releases defaulted to the database superuser `root` with a known password, which
> meant a missing or unreadable overlay silently connected as `root`.
>
> Grant the account only what DrugRef needs on its own schema, and set `db_url`,
> `db_user` and `db_password` in `${user.home}/drugref2.properties` (see **Loading
> Order** above). In the CARLOS Debian deployment the `carlos-emr-drugref` package
> renders this file for you.

### Database Support

The application supports two database backends, selected by the JDBC URL:

| Database | Driver | URL Pattern |
|----------|--------|-------------|
| MySQL / MariaDB | `org.mariadb.jdbc.Driver` | `jdbc:mariadb://host:port/dbname` |
| PostgreSQL | `org.postgresql.Driver` | `jdbc:postgresql://host:port/dbname` |

MariaDB Connector/J 3.5.11 supplies the MySQL/MariaDB driver. Existing
`com.mysql.cj.jdbc.Driver` / `com.mysql.jdbc.Driver` properties and `jdbc:mysql:`
URLs are translated internally; operators do not need to rewrite existing files.
The pool, import helper and startup table-swap recovery use the same compatibility
adapter. `serverTimezone` remains accepted, and UTC is the default only when no
timezone is configured. Query options in `db_url` are supported without appending
a second `?`.
MySQL URLs retain connection-property precedence over URL query options after
normalization. Native MariaDB URLs retain their opposite precedence: URL query
options override connection properties. Host-specific options retain their
host precedence.
For native URLs, conflicting case variants or aliases for options canonicalized
by the adapter fail with a configuration error rather than depending on
property-map iteration order. Other native option names keep MariaDB's behavior.
Equivalent normalized values remain accepted, including after normalization
when connection properties are supplied later.

The adapter preserves legacy TLS policy: the default and `sslMode=PREFERRED`
encrypt when the server supports TLS without verifying its certificate, and
fall back to plaintext only when TLS is unavailable. `sslMode=trust` requires
TLS without certificate verification. Explicit `sslMode=verify-ca` and
`sslMode=verify-full` retain certificate and hostname verification respectively;
the legacy `VERIFY_CA` and `VERIFY_IDENTITY` spellings are also accepted.
Native `sslMode=allow` retains its certificate-verifying behavior.
Normalized MySQL URLs retain their original TLS flag semantics. For native
`jdbc:mariadb:` URLs, explicit `useSsl`/`useSSL` flags retain MariaDB's exact
case-sensitive names and values: `true`, `1`, or an empty value enable verified
TLS. With `useSsl=true`, `trustServerCertificate=true` selects unverified TLS,
while `disableSslHostnameVerification=true` retains CA verification without
hostname verification. These two flags do not enable TLS on their own: without
`useSsl=true`, an explicit `sslMode` is retained and otherwise TLS is disabled. An enabled
native flag overrides the global `sslMode`; an explicit
host `sslMode` overrides the global policy. Native address descriptors retain
MariaDB's supported host, port, type, SSL mode, pipe and local socket fields.
Other native descriptor fields remain ignored; they do not change global TLS,
certificate-store or LOCAL INFILE policy. Connections without TLS options retain
the application's existing PREFERRED default described above.
Native system-store fallback and LOCAL INFILE flags retain MariaDB's Boolean
tokens, including an empty value for true; unsupported `yes`/`no` values fail.
MySQL-style configuration (`jdbc:mysql:` URLs, with their connection properties
and address descriptors) keeps MySQL Connector/J's `yes` and `no` spellings, in
any letter case, for every MariaDB connection option backed by a Boolean
setting, such as `allowPublicKeyRetrieval`, `useServerPrepStmts`,
`cachePrepStmts`, `useCompression`, `allowMultiQueries`, `tcpKeepAlive` and
`nullCatalogMeansCurrent`: they become `true` and `false` (carlos-emr/carlos#5969).
The option list is read from the shipped MariaDB driver. As in Connector/J,
these names match without regard to case and the later source wins: one
spelling is kept per option. For options the adapter does not check itself,
other values reach MariaDB unchanged, which refuses anything but `true`,
`false`, `1`, `0` or an empty value with an error naming the option. Native
`jdbc:mariadb:` URLs do not get this translation.
Legacy `tlsVersions` / `enabledTLSProtocols` and `tlsCiphersuites` /
`enabledSSLCipherSuites` retain their protocol and cipher restrictions through
the corresponding MariaDB options. Legacy certificate-store aliases remain
supported as well.

Empty strings read through numeric JDBC getters continue to produce zero by
default, matching the former driver. `emptyStringsConvertToZero=false` retains
the explicit opt-out, and string reads still return the original empty string.

FLOAT, REAL and DOUBLE columns read as text keep the former driver's printed
Java double (`100.0`, `1.0E7`) instead of the server's text (`100`), and keep
its `getBigDecimal` scale. BIT columns read as text keep their signed number
(`1`, `5`) instead of `b'101'`; BIT(1) reads as a `Boolean` object, BIT metadata
names `java.lang.Boolean`, and BIT values convert to `double`, `float` and
`BigDecimal` as unsigned numbers (carlos-emr/carlos#5968). The CARLOS connector
migration guide lists the few former-driver behaviours that are not reproduced.

`DrugrefProperties.isMysql()` recognizes both MySQL and MariaDB URLs so imported
search indexes continue to use the MySQL/MariaDB prefix-index syntax.
`isPostgres()` retains its existing meaning.

---

## Access control

DrugRef speaks XML-RPC without user authentication, so it admits callers by network
address, or by an optional shared secret. `DrugrefService` enforces this itself on
every POST, so it holds even where a context descriptor is missing or wrong:

1. **Caller gate.** The caller (`request.getRemoteAddr()`, i.e. after any
   `RemoteIpValve`) must be a loopback address or inside `drugref.allowedRemoteAddresses`,
   or the request must carry the configured `drugref.sharedSecret` in its
   `X-DrugRef-Secret` header. Anyone else gets HTTP 403 and nothing is read or dispatched.
2. **Size cap.** A body over 256 KiB gets HTTP 413: refused on its declared
   `Content-Length`, or, for a chunked body, after reading one byte past the cap.
3. **Method list.** Only the methods in `DrugrefRemoteMethods` are callable: the
   read-only lookups CARLOS uses, and the administrative `updateDB` (rebuilds the
   whole database) and `getUpdateStatus` (its progress, whose failure text can name
   database hosts and paths). The administrative two additionally need the caller to
   be loopback, or at an address in both `drugref.adminAllowedRemoteAddresses` and
   `drugref.allowedRemoteAddresses`; any other admitted caller gets fault code 403.
   The shared secret does not grant them and does not stand in for
   `drugref.allowedRemoteAddresses` here.

GET is not gated by the servlet: it reaches no handler method and answers 405 from
any address, which deployment health checks use. Where an external descriptor adds an
address valve, that valve answers 403 to an address it does not list, GET included.

### Settings

Both settings take IP addresses and CIDR ranges, IPv4 and IPv6, separated by commas
(`10.0.0.0/8,fd00::/8,192.0.2.7`). Loopback is always allowed and need not be listed.
Host names are not accepted, and no entry or caller address is ever looked up in DNS.
An IPv4-mapped IPv6 range is read as written, in IPv6 bits: `::ffff:192.0.2.0/120`
covers 192.0.2.0 to 192.0.2.255, and a prefix outside 96 to 128 is refused. The servlet
logs and skips an entry that does not parse, so a typo narrows access instead of
widening it. An address in
`drugref.adminAllowedRemoteAddresses` must also be admitted by
`drugref.allowedRemoteAddresses`: an administrator-listed address that is not, is not an
administrator, even when its requests carry the shared secret.

Each is read once, when the servlet starts, from the JVM system property of that name
(`CATALINA_OPTS=-Ddrugref.allowedRemoteAddresses=...`), or else from
`drugref2.properties`; either works. The effective lists are logged at startup
(`DrugRef: XML-RPC callers allowed from: ...`). The WAR's own context descriptor adds
no address check of its own, so these settings are the whole address rule unless an
external descriptor adds a valve (see [Context descriptor](#context-descriptor)).

| Deployment | How CARLOS reaches DrugRef | Setting needed |
|------------|----------------------------|----------------|
| CARLOS Debian package | same Tomcat, `http://127.0.0.1:18080/...` | none |
| carlos-podman | same pod network namespace, `http://127.0.0.1:8180/...` | none |
| Separate container or host (e.g. the CARLOS devcontainer, `http://drugref:8080/...` over a bridge network) | the caller's container or host address | `drugref.allowedRemoteAddresses` covering CARLOS, and `drugref.adminAllowedRemoteAddresses` too if CARLOS's Update DrugRef Database page should work |

For the CARLOS devcontainer that means, for example,
`DRUGREF_CATALINA_OPTS="-Ddrugref.allowedRemoteAddresses=172.16.0.0/12,10.0.0.0/8,192.168.0.0/16 -Ddrugref.adminAllowedRemoteAddresses=172.16.0.0/12,10.0.0.0/8,192.168.0.0/16"`.

### Shared secret

`drugref.sharedSecret` admits a request that carries the same value in an
`X-DrugRef-Secret` header, whatever address the servlet sees it from. It is meant for
clients whose address cannot be pinned down in advance. Things to know before setting it:

- **CARLOS does not send it.** CARLOS's XML-RPC client sends no custom headers, so
  CARLOS itself still needs loopback or `drugref.allowedRemoteAddresses`.
- **Read-only methods only.** The secret never grants `updateDB` or
  `getUpdateStatus`. Those still need loopback, or an address in both
  `drugref.adminAllowedRemoteAddresses` and `drugref.allowedRemoteAddresses`; a caller
  the secret alone admitted gets fault code 403 from them wherever its address is listed.
- **At least 32 characters** after trimming, for example `openssl rand -hex 32`. A
  shorter value is logged as an error and ignored, so the gate stays address-only.
- **`drugref2.properties` only.** A `-D` system property would be visible to every
  local user in the process list, so none is read. Keep the file readable only by the
  Tomcat user. The value is never logged; the startup line only says
  `or with a valid X-DrugRef-Secret` when one is in force.
- **Cleartext over HTTP.** Anyone who can watch the traffic can replay the header. Use
  it only on a private network or behind TLS.
- **An external descriptor's valve comes first.** The WAR's own descriptor has no
  address valve, but an external descriptor may add one (each CARLOS deployment's
  does). Tomcat runs it before the servlet reads the header, so a secret-bearing
  caller at an address that valve does not list gets HTTP 403 all the same.

### Context descriptor

`src/main/webapp/META-INF/context.xml` declares no valve: `DrugrefService` is the
access control, and the servlet is the only thing the WAR serves (no other servlet,
filter, JSP or static file; `ContextDescriptorTest` fails the build if one is added).
An address valve there would run before the servlet and see neither
`drugref2.properties`, the shared secret nor the GET rule, so it would refuse callers
the servlet admits. Earlier versions declared a `RemoteCIDRValve` whose
`${name:default}` placeholder Tomcat never resolved, so with that descriptor in use
DrugRef refused every caller, loopback included.

An external descriptor (`$CATALINA_BASE/conf/Catalina/localhost/drugref2.xml`)
replaces the WAR's file entirely. The CARLOS Debian package, carlos-podman and the
devcontainer in the CARLOS repository (carlos-emr/carlos; this repository's own
devcontainer deploys the WAR alone) each install one with its own `RemoteCIDRValve`. Such a valve is
an extra address check that Tomcat applies first: keep its `allow` list in step with
`drugref.allowedRemoteAddresses`, and include the address of any shared-secret
client. The servlet's own checks apply either way.

---

## Spring Configuration (`spring_config.xml`)

Located at `src/main/resources/spring_config.xml`.

### DataSource (HikariCP)

```xml
<bean id="dataSource" class="io.github.carlos_emr.drugref2026.util.DrugrefDataSource" destroy-method="close">
    <property name="driverClassName" value="${db_driver}" />
    <property name="jdbcUrl" value="${db_url}" />
    <property name="username" value="${db_user}" />
    <property name="password" value="${db_password}" />
    <property name="maximumPoolSize" value="32" />
    <property name="minimumIdle" value="2" />
    <property name="connectionTimeout" value="10000" />
    <property name="autoCommit" value="false" />
</bean>
```

Property placeholders (`${db_url}`, etc.) are resolved by `SpringPropertyConfigurer`, which injects the `DrugrefProperties` singleton.

### JPA / Hibernate

```xml
<bean id="entityManagerFactory"
      class="org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean">
    <property name="packagesToScan"
              value="io.github.carlos_emr.drugref2026.ca.dpd" />
    <property name="jpaProperties">
        <props>
            <prop key="hibernate.format_sql">true</prop>
            <prop key="hibernate.hbm2ddl.auto">validate</prop>
        </props>
    </property>
</bean>
```

- **Entity scan**: `io.github.carlos_emr.drugref2026.ca.dpd`
- **Schema validation**: `hibernate.hbm2ddl.auto=validate` -- Hibernate validates that JPA entities match the database schema at startup. Tables are created/managed by `DPDImport`, not by Hibernate DDL.
- **SQL logging**: `showSql=true` and `hibernate.format_sql=true`

### Transaction Management

```xml
<bean id="txManager"
      class="org.springframework.orm.jpa.JpaTransactionManager"
      autowire="byName" />
<tx:annotation-driven transaction-manager="txManager" />
```

Spring's `@Transactional` annotation is enabled for declarative transaction management.

### Task Executor

```xml
<bean id="taskScheduler"
      class="org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor">
    <property name="corePoolSize" value="2" />
    <property name="maxPoolSize" value="4" />
    <property name="queueCapacity" value="10" />
    <property name="threadNamePrefix" value="drugref-task-" />
</bean>
```

Used by `InteractionsCheckerFactory` for background Medi-Span data loading and status checks.

### Component Scan

```xml
<context:component-scan base-package="io.github.carlos_emr.drugref2026" />
```

Discovers `@Repository`, `@Service`, and `@Component` annotated classes (primarily `TablesDao`).

---

## Web Configuration (`web.xml`)

Located at `src/main/webapp/WEB-INF/web.xml`. Jakarta EE 6.1.

### Servlet

```xml
<servlet>
    <servlet-name>DrugrefService</servlet-name>
    <servlet-class>io.github.carlos_emr.drugref2026.DrugrefService</servlet-class>
</servlet>
<servlet-mapping>
    <servlet-name>DrugrefService</servlet-name>
    <url-pattern>/DrugrefService</url-pattern>
</servlet-mapping>
```

XML-RPC endpoint at `/drugref2/DrugrefService`.

### Startup Listener

```xml
<listener>
    <listener-class>io.github.carlos_emr.drugref2026.util.StartUp</listener-class>
</listener>
```

Initializes properties and Medi-Span interaction checker on deployment.

During undeploy, DrugRef stops interaction polling and rejects new database
updates, then waits for the current update to finish its commit or recovery before
closing Spring and Hikari. This can delay undeploy while a DPD download or rebuild
is active; it prevents the old deployment from changing shared tables after a new
deployment starts recovery.

### Context Parameters

```xml
<context-param>
    <param-name>DRUGREF_PROPERTIES_PATH</param-name>
    <param-value>${user.home}/</param-value>
</context-param>

<context-param>
    <param-name>contextConfigLocation</param-name>
    <param-value>classpath:spring_config.xml</param-value>
</context-param>
```

### Session

- Session timeout: 30 minutes
- No welcome file: DrugRef is a machine-to-machine XML-RPC service and serves no
  browser pages. A GET of the context root returns 404.

---

## Logging (`log4j.xml`)

Located at `src/main/resources/log4j.xml`. Uses Log4j 2 with XML configuration. Log levels and appenders are configured here.

---

## Key Configuration Files

| File | Location | Purpose |
|------|----------|---------|
| `drugref.properties` | `src/main/resources/` | Bundled default properties |
| `drugref2.properties` | `${user.home}/` (external) | Environment-specific overrides |
| `spring_config.xml` | `src/main/resources/` | Spring beans, DataSource, JPA, transactions |
| `web.xml` | `src/main/webapp/WEB-INF/` | Servlet mapping, listeners, context params |
| `log4j.xml` | `src/main/resources/` | Logging configuration |
| `persistence.xml` | `src/main/resources/META-INF/` | JPA persistence unit definition |

## Connector regression tests

`mvn -B -ntp verify` runs the unit suite and packages the WAR. CI also runs
`MariaDbConnectorTest` against physical MariaDB 11.8.8. For a local disposable
server, provide `DRUGREF_TEST_MARIADB_URL` (for example,
`jdbc:mariadb://127.0.0.1:3306/`), `DRUGREF_TEST_MARIADB_USER`, and
`DRUGREF_TEST_MARIADB_PASSWORD` to the same Maven command. The user must be able
to create and drop databases: the tests create a uniquely named
`drugref_connector_*` schema and remove that schema afterward. Without the URL,
only these physical-server tests are skipped.
