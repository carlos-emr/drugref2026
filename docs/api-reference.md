# XML-RPC API Reference

## Protocol

- **Transport**: HTTP POST
- **Content-Type**: `text/xml`
- **Endpoint**: `/drugref2/DrugrefService`
- **Specification**: XML-RPC 1.0

Parameters and return values are serialized using standard XML-RPC types: `int`, `boolean`, `string`, `double`, `dateTime.iso8601`, `base64`, `array` (Java `Vector`), and `struct` (Java `Hashtable`).

### Who may call what

XML-RPC carries no user credentials, so `DrugrefService` gates every POST itself:

| Check | Default | Refusal |
|-------|---------|---------|
| Caller address is loopback or in `drugref.allowedRemoteAddresses`, or the `X-DrugRef-Secret` header matches `drugref.sharedSecret` | loopback only (no secret) | HTTP 403, body unread |
| Request body is at most 256 KiB (262,144 bytes) | always | HTTP 413, dispatch never runs; a declared `Content-Length` over the cap is refused unread, a chunked body after at most 256 KiB + 1 byte is read |
| Method is on the remote list (`DrugrefRemoteMethods`) | always | fault code `0`, `No method '...' ... is available` (the same answer as a method that does not exist) |
| Administrative method (`updateDB`, `getUpdateStatus`): caller is loopback, or its address is in both `drugref.adminAllowedRemoteAddresses` and `drugref.allowedRemoteAddresses` (the shared secret counts for neither) | loopback only | fault code `403` |

These checks are the servlet's, and the WAR's own `META-INF/context.xml` adds none in
front of them. An external context descriptor can: each CARLOS deployment installs one
whose `RemoteCIDRValve` Tomcat applies first, and a caller it refuses gets HTTP 403
before any check above, the shared secret included. A shared-secret client therefore
also needs its address in such a valve where one is installed; see
[configuration.md](configuration.md#context-descriptor).

Only the methods documented below **without** a *Not remotely callable* note are
on the remote list: the read-only lookups CARLOS calls, plus the two administrative
methods. A public method added to `Drugref` is not callable until it is added to
`DrugrefRemoteMethods`. The servlet does not gate GET: it answers 405 from any address
(where an external descriptor's valve is installed, an address the valve does not list
gets that valve's 403 instead). See
[configuration.md](configuration.md#access-control) for the address settings and the
shared secret.

## Request/Response Format

**Request:**
```xml
<?xml version="1.0"?>
<methodCall>
  <methodName>get_drug_by_DIN</methodName>
  <params>
    <param><value><string>02241985</string></value></param>
    <param><value><boolean>1</boolean></value></param>
  </params>
</methodCall>
```

**Response:**
```xml
<?xml version="1.0"?>
<methodResponse>
  <params>
    <param>
      <value>
        <array><data>
          <value><struct>
            <member><name>din</name><value><string>02241985</string></value></member>
            <member><name>name</name><value><string>ASPIRIN</string></value></member>
          </struct></value>
        </data></array>
      </value>
    </param>
  </params>
</methodResponse>
```

---

## Drug Search Methods

### `list_search_element(String searchStr)`
Basic drug name search.

### `list_search_element2(String searchStr)`
Extended search that resolves available formulation types using the AI (Active Ingredient) code.

### `list_search_element3(String searchStr)`
Enhanced search (algorithm v4) with **left-anchored** matching. This is the primary search method used by EMR clients. Results are capped at 60 rows. Two-phase search:
1. Direct prefix match on brand names (cat 13) and new generics (cat 18, 19)
2. Multi-keyword AND match for remaining slots

### `list_search_element3_right(String searchStr)`
Same as `list_search_element3` but with **right-anchored** (suffix) matching.

### `list_search_element_route(String str, String route)`
Search filtered by route of administration (e.g., `"ORAL"`, `"TOPICAL"`, `"IV"`).

### `list_search_element_select_categories(String str, Vector cat)`
Search filtered by specific drug categories. Left-anchored.

### `list_search_element_select_categories_right(String str, Vector cat)`
Same as above but with right-anchored matching.

**All search methods return:** `Vector<Hashtable>` with keys:
- `name` -- drug name
- `category` -- search category code (see below)
- `id` -- search table primary key

### Search Category Codes

| Code | Meaning | Examples |
|------|---------|---------|
| 8 | ATC classification | `N02BE01 - ACETAMINOPHEN` |
| 11 | Generic single ingredient | `ACETAMINOPHEN` |
| 12 | Generic multi-ingredient | `ACETAMINOPHEN / CODEINE` |
| 13 | Brand name | `TYLENOL` |
| 14 | Individual active ingredient | `ACETAMINOPHEN` |
| 18 | New generic single + form | `ACETAMINOPHEN 500MG TABLET` |
| 19 | New generic multi + form | `ACETAMINOPHEN 300MG / CODEINE 30MG TABLET` |

---

## Drug Lookup Methods

### `get_drug(String pKey, boolean html)`
Retrieve full drug details by `CdDrugSearch.id`, the search-table primary key, as a string. To look up a drug by DIN, use `get_drug_by_DIN`.

### `get_drug(int pKey, boolean html)`
Convenience overload accepting the same `CdDrugSearch.id` as an integer.

### `get_drug_by_DIN(String DIN, boolean bvalue)`
Retrieve full drug details by DIN (Drug Identification Number), including leading zeros. The product's DPD drug code links the product to its catalogue details. An unknown DIN returns an empty array. An ambiguous product or a failed query returns a nonzero XML-RPC fault. DIN lookups remain available while a DPD update downloads its archives. During an in-place rebuild, they return a fault until a complete catalogue is committed or restored. When a catalogue ingredient has no recorded strength, both DIN and representative-generic monographs return blank strength and unit fields.

### `get_drug_2(String pkey, boolean html)`
Retrieve drug details with category-aware handling:
- **Category 13** (brand): fetched directly
- **Category 18/19** (generic composite): drug code is `"aiCode+formCode"`, resolved to a representative example

**Lookup methods return:** `Vector<Hashtable>` with drug record fields including DIN, brand name, active ingredients, ATC codes, route, form, etc.

---

## Identifier Resolution Methods

*Not remotely callable.* These are internal helpers of `get_drug_by_DIN`; no CARLOS
code calls them, so they are not on the remote list.

### `get_drug_pkey_from_DIN(String DIN)`
Resolve a DIN to a product-table row ID. Returns `0` if absent. Product-table IDs and search-table IDs are independent.

### `get_drug_pkey_from_drug_id(String drugId)`
Resolve a numeric drug ID (as String) to the internal primary key. Returns `0` for non-numeric or missing values.

### `get_drug_id_from_DIN(String DIN)`
Resolve a DIN to the DPD drug code. Returns `0` if not found.

---

## Drug Property Methods

### `get_form(String pKey)`
Get the pharmaceutical form (e.g., TABLET, CAPSULE, CREAM) for a drug.

### `get_generic_name(String drugID)`
Get the generic (non-proprietary) name for a drug.

### `get_inactive_date(String str)`
Get the date a drug product was withdrawn or discontinued.

---

## Brand/Generic Methods

### `list_brands_from_element(String drugID)`
List all brand-name products associated with a given active ingredient.

---

## Therapeutic Classification Methods

### `get_atc_name(String atc)`
Get the therapeutic class name for an ATC code (e.g., `"N02BE01"` returns acetaminophen/paracetamol info).
*Not remotely callable* (no CARLOS code calls it).

### `get_atcs_by_din(String din)`
Get all ATC codes associated with a DIN. Returns `Vector<String>`.

### `list_drug_class(Vector Dclass)`
Get all drugs belonging to the specified therapeutic class codes.

---

## Allergy Warning Methods

### `get_allergy_warnings(String atcCode, Vector allergies)`
Check a drug (by ATC code) against a patient's known allergies. Returns matching warnings.

### `get_allergy_classes(Vector allergies)`
Get the drug classes associated with the given allergy identifiers.

---

## Drug Interaction Methods

### `interaction_by_regional_identifier(Vector listOfDins, int minSignificates)`
Check for drug-drug interactions among a list of DINs (the patient's current medications).

**Process:**
1. Repeated DINs are checked once. A list naming more than 500 distinct DINs (`Drugref.MAX_INTERACTION_DINS`) is not checked: the answer is a single entry named `Interactions Not Checked`, with significance `3`, whose body gives the count and the limit
2. Pairwise interaction check between the distinct DINs (O(n^2) in their number); each DIN is resolved once, so an unknown DIN costs one "like DIN" query, not one per pair
3. Food and ethanol interaction check for each distinct DIN
4. Results converted to Hashtable format for XML-RPC transport, each interaction record once, in the order first found

A DIN the interaction data does not hold has no classes and adds nothing. A DIN whose lookup fails (the "like DIN" fallback queries the database) stops the whole check: the answer is a single `Interactions Not Checked` entry saying so, never the records the other DINs found or an empty list.

**Returns:** `Vector<Hashtable>` where each entry contains:

| Key | Type | Description |
|-----|------|-------------|
| `id` | String | Interaction identifier |
| `updated_at` | Date | Data publication date |
| `name` | String | Warning text summary |
| `body` | String | HTML-formatted detail (effect, mechanism, management, discussion, references, copyright, disclaimer) |
| `significance` | String | Severity level (1=minor, 2=moderate, 3=major) |
| `evidence` | String | Evidence quality |
| `reference` | String | Reference citation |
| `author` | String | `"Medi-Span"` |
| `trusted` | Boolean | Always `true` |

**License expiry behavior:**
- Active license: normal operation
- 50-60 days expired: warning prepended, checks still run. An answer that says `Interactions Not Checked` (too many DINs, or a failed lookup) is still that one entry alone: the warning and that entry share `id` `0` and `updated_at`, which CARLOS uses to key entries, so CARLOS would otherwise keep the warning and drop the entry
- >60 days expired: checks blocked, only expiry error returned

---

## Database Management Methods

`updateDB()` and `getUpdateStatus()` are **administrative**: they run only for a caller on
loopback, or at an address listed in both `drugref.adminAllowedRemoteAddresses` and
`drugref.allowedRemoteAddresses`. How another caller is refused depends on where it stops:

- A caller the address gate refuses (not loopback, not in `drugref.allowedRemoteAddresses`,
  no valid `X-DrugRef-Secret`) gets **HTTP 403** before its request is read, so it never
  receives an XML-RPC response at all.
- A caller the gate admits but who may not administer gets XML-RPC **fault code `403`**.
  That covers an address in `drugref.allowedRemoteAddresses` only, and any caller admitted
  by the shared secret alone, even when its address is in
  `drugref.adminAllowedRemoteAddresses`.

CARLOS calls both over loopback in its Debian and podman deployments.
`getLastUpdateTime()` is an ordinary read-only method (CARLOS calls it on every
prescription page load).

### `updateDB()`
Trigger a full database update from Health Canada's DPD data. Launches `RxUpdateDBWorker` in a background thread.

**Returns:** `"running"` if a new update was started, `"updating"` if one is already in progress, or `"error"` if the worker thread could not be started (the in-progress flag is cleared in that case, so the call can be retried).

### `getLastUpdateTime()`
Get the timestamp of the most recent successful database update.

**Returns:** Date/time string, `"updating"` if an update is in progress, or `null` if no history exists.

### `getUpdateStatus()`
Report the outcome of the most recent `updateDB()` attempt in this JVM. Use it to
poll after `updateDB()`: `getLastUpdateTime()` cannot tell a running update from
one that failed.

**Returns:** `struct` with string members:

| Key | Values |
|-----|--------|
| `state` | `IDLE` (no attempt since startup), `RUNNING`, `SUCCEEDED`, `FAILED` |
| `step` | Pipeline step in progress, or the one that failed (e.g. `downloading Health Canada DPD archives`) |
| `message` | Summary on success; on failure the step and root cause, and whether the previous dataset was restored |
| `startedAt` / `finishedAt` | `yyyy-MM-dd HH:mm:ss` in the server's zone, or empty |
| `lastUpdate` | Newest `history` timestamp, or empty; never `"updating"` |

A failed update restores the previous dataset and clears the in-progress flag,
so `updateDB()` can be called again without restarting the service.

---

## Service Metadata Methods

### `identify()`
Returns a human-readable identification string for the service.

### `version()`
Returns the service version string.

### `list_available_services()`
Returns a `Vector` of all available XML-RPC method names.
*Not remotely callable* (no CARLOS code calls it).

### `list_capabilities()`
Returns a `Hashtable` of the service's capabilities.
*Not remotely callable* (no CARLOS code calls it).

### `fetch(String attribute, Vector key)`
Generic attribute fetch that delegates to the plugin system. Used for extensible lookups.
