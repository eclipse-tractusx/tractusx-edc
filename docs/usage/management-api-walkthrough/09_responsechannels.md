# Using transfer process response channels

In certain cases, a dataspace consumer might need to send feedback messages to the transfer process counterpart.
This bidirectional exchange of information requires two separate channels: one forward channel where data flows from the
provider to the consumer, and a response channel (back channel) where data flows in the reverse
direction.
The connector component permits such bidirectional flow of information to be realized. It allows dataspace providers
to set a response channel endpoint for their offered assets. When this response channel is defined by the provider,
a consumer can request the endpoint information during a transfer process request. The information will be sent to
consumer as part of the requested EDR in case of a PULL transfer scenario, or as new EDR in the case of PUSH scenario.



## HTTP response channels

The HTTP wire protocol is the only supported protocol for response data communication as of now. Given the
below-mentioned considerations, and by following the demonstrated process, a dataspace consumer can send response
messages to a provider.

## Configuration requirements

For a provider to be able to effectively define and distribute response channels, a connector operator has to enable the 
generation of HTTP response channel endpoints for a certain connector installation, by setting the following configuration:

```
edc.dataplane.api.public.response.baseurl
# A common practice is to use <DATAPLANE_PUBLIC_ENDPOINT>/responseChannel
```

## Definition of an asset with a response channel

A data provider can define a response channel endpoint for a specific asset by defining a `responseChannel` json object
within the usual `dataAddress`. This `responseChannel` object is a `DataAddress` itself, and will contain the 
addressing information for the response channel.

```json
{
  "@context": {
    "@vocab": "https://w3id.org/edc/v0.0.1/ns/",
    "dct": "http://purl.org/dc/terms/"
  },
  "@type": "Asset",
  "@id": "{{ASSET_ID}}",
  "dataAddress": {
    "@type": "DataAddress",
    "type": "{{SUPPORTED_TYPE}}",
    "someDataAddressProperty": "someValue",
    "responseChannel": {
        "@type": "DataAddress",
        "type": "HttpData",
        "baseUrl": "{{RESPONSE_CHANNEL_HTTP_ENDPOINT}}",
        "proxyPath": "true",
        "proxyMethod": "true",
        "proxyBody": "true"
    }
  }
}
```

## Getting an EDR with response channel properties

Given the above requirements are met, the consumer client is able to start a transfer process and indicate the intention
to receive response channel information in an EDR. For this to happen, the transferType attribute of the transfer
process request needs to include the type of the response channel protocol. Since HTTP is the only supported protocol,
`HttpData` is the response type to be used.

As an example, for the following transfer process request:

```json
{
  "@context": {
    "@vocab": "https://w3id.org/edc/v0.0.1/ns/"
  },
  "@type": "TransferRequest",
  "assetId": "{{ASSET_ID}}",
  "contractId": "{{CONTRACT_AGREEMENT_ID}}",
  "counterPartyAddress": "{{CONNECTOR_ADDRESS}}",
  "protocol": "dataspace-protocol-http:2025-1",
  "transferType": "HttpData-PULL",
  "callbackAddresses": []
}
```

Changing the `transferType` from `HttpData-PULL` to `HttpData-PULL-HttpData`, indicates the intention to receive
response channel details. Other possible `transferType` combinations can be discovered within `dcat:distribution`
when requesting a providers' catalog. Usually, when a provider offers an asset with a response channel, only distributions
with the corresponding response channel type will be available. If none of the available distributions contains 
response channel information it means that particular dataset does not support a response channel.

## Sending messages to the response channel

Once the right EDR has been identified using the EDR Management API, it should contain information about the forward
channel endpoint (as it usually has for a PULL transfer) and additional details for the response channel endpoint.
The forward channel still works the as if the response channel wasn't requested.
To use the response channel the same process as for any other transfer using an [EDR](07_edrs.md) can be used, but
`responseChannel-endpoint` should be used instead of `endpoint` and `responseChannel-authorization` instead of
`authorization`.

```json
{
  "@type": "DataAddress",
  (...)
  "responseChannel-endpoint": "<DATAPLANE_HOST>/public/responseChannel",
  "responseChannel-authorization": "<RESPONSE_CHANNEL_AUTH_TOKEN>",
  (...)
  "endpoint": "<DATAPLANE_HOST>/public",
  "authorization": "<AUTH_TOKEN>",
  (...)
  "@context": {
    "tx": "https://w3id.org/tractusx/v0.0.1/ns/",
    "tx-auth": "https://w3id.org/tractusx/auth/",
    "@vocab": "https://w3id.org/edc/v0.0.1/ns/",
    "edc": "https://w3id.org/edc/v0.0.1/ns/",
    "odrl": "http://www.w3.org/ns/odrl/2/"
  }
}
```

## Notice

This work is licensed under the [CC-BY-4.0](https://creativecommons.org/licenses/by/4.0/legalcode).

- SPDX-License-Identifier: CC-BY-4.0
- SPDX-FileCopyrightText: 2025 Contributors of the Eclipse Foundation
- Source URL: [https://github.com/eclipse-tractusx/tractusx-edc](https://github.com/eclipse-tractusx/tractusx-edc)