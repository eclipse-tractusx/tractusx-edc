# Business Partner Validation Extension

This extension manages Business Partner Groups: it stores which groups a Business Partner Number (BPN) belongs to, and
provides the Management API endpoint `/v3/business-partner-groups` to maintain them. A participating company may, for
example, categorize other dataspace participants in the groups `"customer"`, `"gold_customer"` and
`"platin_customer"`, and show certain assets only to one of them.

The modules are:

- `bpn-validation-spi`: the `BusinessPartnerStore` and the events that are emitted when groups change.
- `bpn-validation-core`: an in-memory `BusinessPartnerStore`, used when no other store is configured.
- `bpn-validation-api`: the `/v3/business-partner-groups` endpoint.
- `business-partner-store-sql`: a PostgreSQL `BusinessPartnerStore`.

The policy functions that use these groups are part of the `cx-policy` extension and follow the Catena-X policy
standard (CX-0152), with the namespace `https://w3id.org/catenax/2025/9/policy/`:

- `BusinessPartnerGroup`: the BPN of the consumer must (`isAnyOf`) or must not (`isNoneOf`) be in one of the given
  groups.
- `BusinessPartnerNumber`: the BPN of the consumer, taken from its BPN credential, must (`isAnyOf`) or must not
  (`isNoneOf`) be one of the given BPNs.

Both are constraints of access policies. They are evaluated in the `catalog` scope, which applies when the catalog is
requested and again when a contract negotiation starts.

> **_NOTE:_** The legacy constraints `BusinessPartnerNumber` and `BusinessPartnerGroup` of the namespace
> `https://w3id.org/tractusx/v0.0.1/ns/` were removed in version 0.14 and are no longer evaluated. See the
> [migration guide](../../docs/migration/2026_12-Version_0.13.x_0.14.x.md).

## Business Partner Group Policy

### Example

```json
{
  "@context": [
    "https://w3id.org/dspace/2025/1/odrl-profile.jsonld",
    "https://w3id.org/catenax/2025/9/policy/context.jsonld",
    {
      "@vocab": "https://w3id.org/edc/v0.0.1/ns/"
    }
  ],
  "@type": "PolicyDefinition",
  "@id": "some-policy-id",
  "policy": {
    "@type": "Set",
    "permission": [
      {
        "action": "access",
        "constraint": {
          "leftOperand": "BusinessPartnerGroup",
          "operator": "isAnyOf",
          "rightOperand": ["gold_customer", "platin_customer"]
        }
      }
    ]
  }
}
```

The policy is fulfilled when the consumer's BPN belongs to the group `gold_customer` or `platin_customer`. The
connector resolves the consumer's DID to its BPN and looks up the BPN's groups in the `BusinessPartnerStore`. With
`isNoneOf`, the policy is fulfilled when the BPN belongs to none of the groups.

### Manipulating groups

The `bpn-validation-api` module provides a simple CRUD REST API to manipulate associations between BPN and group. Each
BPN is stored in an internal database together with the groups that it was assigned. The OpenAPI specification can be
found [here](https://eclipse-tractusx.github.io/tractusx-edc/openapi/control-plane-api/) and [here](https://eclipse-tractusx.github.io/tractusx-edc/openapi/data-plane-api/) .

## Business Partner Number Policy [not recommended]

A `BusinessPartnerNumber` constraint lists the allowed BPNs directly in the policy:

```json
{
  "action": "access",
  "constraint": {
    "leftOperand": "BusinessPartnerNumber",
    "operator": "isAnyOf",
    "rightOperand": ["BPNL00000000001A", "BPNL00000000002B"]
  }
}
```

It is not recommended for production use because it does not scale. Every time a new participant shall be added, the
data provider has to create a new policy and contract definition, because a policy cannot be changed after a contract
that contains it has been negotiated. Use a Business Partner Group policy instead, whose groups can be changed at any
time.
