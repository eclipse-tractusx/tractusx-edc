<!--
 AI Disclosure: This file was largely AI-generated. The AI-generated
 portions are made available under CC0-1.0 and not subject to the
 project's licence. The human contributor has reviewed and verified
 that the content is correct.

 SPDX-License-Identifier: CC-BY-4.0 AND CC0-1.0
 Assisted-by: GitHub Copilot (Claude-Opus-5.5)
-->

# Catalog Performance: What the Catalog Scaling Extension Changes

This document explains why catalog requests become slow with the upstream `DatasetResolver`, what this extension does
differently, and what the initial load tests show. For the functional description of the extension, see the
[README](../README.md).

## TL;DR

| Aspect                         | Upstream `DatasetResolverImpl`                               | `ScalingDatasetResolver` (this extension)                       |
|--------------------------------|--------------------------------------------------------------|-----------------------------------------------------------------|
| Where assets are matched       | Control plane JVM, in memory                                 | Postgres, inside a single query                                 |
| Assets loaded per request      | **All** assets matching the filter (`limit(MAX_VALUE)`)      | Only the requested page (`offset`/`limit` pushed into SQL)      |
| Selector evaluation            | Every asset × every authorized contract definition           | `=` / `in` criteria via GIN index probe, rest only on candidates |
| Paging (`offset`/`limit`)      | Applied **after** all datasets were built (`skip`/`limit`)   | Applied by Postgres, ordered by asset `id` for stable pages     |
| Control plane CPU and memory   | Grows with number of assets × contract definitions           | Depends on distinct policies and matching definitions per page |
| Horizontal scaling             | Limited, each pod repeats the full work                      | Scales with database capacity                                   |

Measured in the initial load tests (see [Load test results](#load-test-results)): roughly **16× more requests per
second**, **less than a third of the control plane CPU** and **about half the response time**.

## Why the Upstream Implementation Is Slow at Scale

In EDC 0.17.0, `DatasetResolverImpl.query(...)`
(`org.eclipse.edc:control-plane-catalog:0.17.0` →
`org/eclipse/edc/connector/controlplane/catalog/DatasetResolverImpl.java`) does the following:

1. It queries the asset index with `offset(0).limit(MAX_VALUE)` (line 76), so **every** asset of the participant
   context that matches the request filter is loaded from the database and materialized as a Java object.
2. For each asset, it tests the asset selector of **every** authorized contract definition by building Java predicates
   (lines 124-126). The number of predicate evaluations is therefore *assets × contract definitions × criteria*.
3. Only afterwards it applies the requested page with `skip(offset)` and `limit(limit)` (lines 83-84).

In Catena-X, assets and contract definitions are typically created in a 1:1 relation. With *N* assets, a single
catalog request therefore performs about *N²* selector evaluations, independent of the requested page size. Requesting
the first 10 datasets costs the same as requesting all of them.

```mermaid
flowchart LR
    subgraph CP["Control plane JVM (does all the work)"]
        direction TB
        R["Catalog request<br/>offset=o, limit=l"] --> CDR["Resolve authorized<br/>contract definitions (D)"]
        CDR --> LOAD["Load ALL assets (A)<br/>limit = MAX_VALUE"]
        LOAD --> MATCH["Match every asset against<br/>every definition in memory<br/><b>A × D predicate evaluations</b>"]
        MATCH --> PAGE["skip(o).limit(l)<br/><i>most results are discarded</i>"]
        PAGE --> DS["Datasets"]
    end
    DB[("Postgres<br/><i>mostly idle</i>")]
    CDR <-->|"contract definitions,<br/>policies"| DB
    LOAD <-->|"A assets over the wire"| DB

    style MATCH fill:#f8d7da,stroke:#c0392b,color:#1f2328
    style LOAD fill:#f8d7da,stroke:#c0392b,color:#1f2328
```

The consequences are visible in the load tests: high CPU and heavy garbage collection on the control plane pod, a
database that is mostly idle, response times above 20 seconds, and HTTP 502 errors as parallelism grows. Adding more
pods does not help much, because every pod repeats the full *A × D* work for every request.

## What This Extension Does Instead

The `ScalingDatasetResolver` evaluates the distinct access policies referenced by the participant's contract
definitions, then moves the matching of authorized definitions and assets into Postgres:

- **Precomputation on write, not on read.** Asset selectors are split into an index-friendly part (`=` and `in`) and
  the remaining criteria by a trigger whenever a contract definition is inserted or updated. The effective properties
  of an asset are stored in a generated column. No catalog request has to repeat this work.
- **Index probe instead of a full scan.** The `=` / `in` part of each selector is evaluated as a JSON containment check
  against a GIN index on `edc_asset.effective_properties`
  ([V1_10_0__Add_CatalogFunctions.sql](../../migrations/connector-migration/src/main/resources/migrations/connector/V1_10_0__Add_CatalogFunctions.sql),
  `idx_edc_asset_effective_props_gin`). Only the candidate
  assets returned by the index are checked against the remaining criteria.
- **Paging in the database.** `offset`, `limit` and the request filter are part of the SQL query, ordered by asset
  `id` ([ScalingDatasetResolver.java](../src/main/java/org/eclipse/tractusx/edc/catalog/ScalingDatasetResolver.java)).
  Only the requested page of assets travels to the control plane.
- **Read-only queries on the existing tables.** The IDs of the authorized access policies are passed to the SQL
  function as a single array parameter. Postgres selects the participant's contract definitions with one of these
  access policies directly from `edc_contract_definitions`, supported by the index
  `idx_edc_contract_definitions_pcid_access_policy`. No data is copied and nothing is written per request.
- **No contract definition lookups.** The query returns the IDs and contract policy IDs of the matching contract
  definitions with each asset, so offers are built without reading contract definitions again. Each distinct contract
  policy is loaded only once per request.

```mermaid
flowchart LR
    subgraph CP["Control plane JVM (light work)"]
        direction TB
        R["Catalog request<br/>offset=o, limit=l"] --> CDR["Resolve authorized<br/>access policies"]
        CDR --> Q["Call edc_find_matching_assets_page<br/>with authorized access policy IDs"]
        Q --> DS["Build datasets<br/>for <b>l</b> assets only"]
    end
    subgraph DB["Postgres (does the matching)"]
        direction TB
        CD[("edc_contract_definitions<br/>filtered by access policy IDs<br/>+ split selectors")]
        GIN[("edc_asset<br/>effective_properties<br/>GIN index")]
        CD -->|"= / in: index probe"| GIN
        GIN -->|"candidates: remaining criteria"| PG["ORDER BY id<br/>OFFSET o LIMIT l"]
    end
    Q -->|"one query,<br/>policy IDs as array"| CD
    PG -->|"l assets + matching definition<br/>and contract policy IDs"| DS

    style PG fill:#d4edda,stroke:#27ae60
    style GIN fill:#d4edda,stroke:#27ae60
```

### Where the work happens

```mermaid
sequenceDiagram
    autonumber
    participant C as Consumer
    participant CP as Control plane
    participant DB as Postgres

    rect rgb(248, 215, 218)
    Note over C,DB: Upstream DatasetResolverImpl
    C->>CP: catalog request (offset, limit)
    CP->>DB: findAll contract definitions
    CP->>CP: evaluate access policies
    CP->>DB: queryAssets(limit = MAX_VALUE)
    DB-->>CP: ALL assets
    CP->>CP: A × D selector evaluations
    CP->>CP: skip(offset).limit(limit)
    CP-->>C: catalog page
    end

    rect rgb(212, 237, 218)
    Note over C,DB: ScalingDatasetResolver
    C->>CP: catalog request (offset, limit)
    CP->>DB: load referenced access policies (single query)
    CP->>CP: evaluate each access policy
    CP->>DB: edc_find_matching_assets_page (authorized policy IDs, filter, ORDER BY id, OFFSET, LIMIT)
    DB->>DB: select definitions by access policy IDs, GIN index probe + remaining criteria
    DB-->>CP: one page of assets + matching definition and contract policy IDs
    CP->>DB: fetch contract policies (once per policy)
    CP-->>C: catalog page
    end
```

## Load Test Results

Initial load tests sent several catalog requests per second to a single control plane pod and tracked the pod's CPU
and memory usage as well as the database utilization. The database was a PostgreSQL instance with 8 CPU cores and
32 GB RAM. For the upstream implementation, the JVM was tuned and the pod's CPU and memory were increased.

|                      | Upstream implementation | This extension | Change                    |
|----------------------|-------------------------|----------------|---------------------------|
| Pod CPU              | 2 cores                 | 0.6 cores      | **-70 %**                 |
| Requests/second      | max. 3                  | ~ 50           | **~ 16× more throughput** |
| Avg. response time   | > 20 s                  | ~ 10 s         | **at least -50 %**        |
| Database utilization | mostly idle             | ~ 40 %         | load moved to Postgres    |

```mermaid
xychart-beta
    title "Throughput (requests per second, higher is better)"
    x-axis ["Upstream", "Catalog scaling"]
    y-axis "requests/s" 0 --> 60
    bar [3, 50]
```

```mermaid
xychart-beta
    title "Control plane CPU (cores, lower is better)"
    x-axis ["Upstream", "Catalog scaling"]
    y-axis "cores" 0 --> 2.5
    bar [2, 0.6]
```

```mermaid
xychart-beta
    title "Average response time (seconds, lower is better; upstream value is a lower bound)"
    x-axis ["Upstream", "Catalog scaling"]
    y-axis "seconds" 0 --> 25
    bar [20, 10]
```

### How the load shifts

```mermaid
flowchart LR
    subgraph before["Upstream"]
        direction TB
        B1["Control plane<br/>CPU-bound, GC pressure<br/>2 cores, 502 errors"]:::hot
        B2[("Postgres<br/>mostly idle")]:::cold
    end
    subgraph after["Catalog scaling"]
        direction TB
        A1["Control plane<br/>0.6 cores"]:::cold
        A2[("Postgres<br/>~40 % utilization<br/>index-backed queries")]:::warm
    end
    before ==>|"move matching<br/>to the database"| after

    classDef hot fill:#f8d7da,stroke:#c0392b
    classDef warm fill:#fff3cd,stroke:#d4a017
    classDef cold fill:#d4edda,stroke:#27ae60
```

### Reading the numbers

- **Throughput is the main gain.** Freeing the control plane from the *A × D* matching lets one pod serve about 16
  times more requests per second. Database load now grows with request parallelism, so capacity can be added where
  the work actually happens (Postgres CPU and memory) instead of
  adding control plane pods that would each repeat the full matching.
- **Response time still depends on the database.** About 10 seconds at ~50 requests per second is measured under
  load. The response time depends on the authorization step, which still runs in the control plane, and on the
  index-backed query, so it is influenced by the number of contract definitions and by the database sizing.
- **The index fast path matters.** The largest gains come from selectors that use `=` or `in`, which is the common
  1:1 asset-to-contract-definition pattern. Selectors with only other operators (for example `like`, `<`, `!=`) are
  still evaluated in Postgres and still benefit from paging in the database, but without the index probe.

### Caveats

- These are **initial** load test results reported by the authors of the extension, before the changes to resolve
  distinct access policies, to return contract policy IDs from the asset query and to replace the temporary
  contract definition table with an array of authorized access policy IDs. The exact numbers of assets and
  contract definitions and the request mix are not part of this document; your results depend on these, on the
  selector operators in use, and on the database sizing.
- Access policies are evaluated in the control plane once per distinct referenced policy and request.
- The known functional divergences from the Java-based matching are listed in the
  [README](../README.md#known-divergences-from-java-based-implementation).

## NOTICE

This work is licensed under the CC-BY-4.0

- SPDX-License-Identifier: CC-BY-4.0
- SPDX-FileCopyrightText: 2026 Contributors to the Eclipse Foundation
- Source URL: https://github.com/eclipse-tractusx/tractusx-edc
