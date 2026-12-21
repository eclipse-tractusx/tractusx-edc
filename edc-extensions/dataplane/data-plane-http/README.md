# Data Plane HTTP

Data plane extension that transfers data from and to HTTP endpoints (`HttpData`).

This extension is a backport of the upstream module `org.eclipse.edc:data-plane-http` (EDC 0.18.2) and replaces it. The
code is unchanged except for the authentication of HTTP sinks:

- **No vault lookup for destinations.** If an `HttpData` address sets `authKey` without `authCode`, upstream reads the
  vault entry named by `secretName` and sends its value as a header, for sources and for sinks. For a source this is
  intended: the address belongs to an asset of this connector. The destination of a provider push transfer is set by the
  consumer, so a consumer could name any entry of the provider's vault and receive its value at an endpoint of its
  choice. In this extension the decorator for sinks has no vault: a destination that sets `authKey` has to carry the
  value in `authCode`, otherwise the sink is not created. Data sources still resolve `secretName` from the vault.

The changed classes are `HttpRequestParamsProviderImpl` and `BaseCommonHttpParamsDecorator`.

## NOTICE

This work is licensed under the [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0).

- AI Disclosure: This file was entirely AI-generated. The AI-generated portions are made available under CC0-1.0 and
  not subject to the project's license. The human contributor has reviewed and verified that the content is correct.
- SPDX-License-Identifier: Apache-2.0 AND CC0-1.0
- SPDX-FileCopyrightText: 2026 Contributors to the Eclipse Foundation
- Assisted-By: Claude Code (claude-fable-5-2)
- Source URL: <https://github.com/eclipse-tractusx/tractusx-edc>
