/*
 * Copyright (c) 2025 Bayerische Motoren Werke Aktiengesellschaft (BMW AG)
 * Copyright (c) 2026 Cofinity-X GmbH
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information regarding copyright ownership.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Apache License, Version 2.0 which is available at
 * https://www.apache.org/licenses/LICENSE-2.0.
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package org.eclipse.tractusx.edc.discovery.cx.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.JsonArray;
import org.eclipse.edc.http.spi.EdcHttpClient;
import org.eclipse.edc.iam.did.spi.resolution.DidResolverRegistry;
import org.eclipse.edc.protocol.dsp.spi.type.Dsp2025Constants;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.web.spi.exception.InvalidRequestException;
import org.eclipse.tractusx.edc.discovery.service.BaseConnectorDiscoveryServiceImpl;
import org.eclipse.tractusx.edc.discovery.spi.CacheConfig;
import org.eclipse.tractusx.edc.discovery.spi.ConnectorDiscoveryRequest;
import org.eclipse.tractusx.edc.spi.identity.mapper.BdrsClient;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Connector discovery for Catena-X. In addition to a DID, it accepts the BPNL of the counterparty as identifier and
 * resolves it to the counterparty's DID with the BDRS.
 */
public class BpnlConnectorDiscoveryServiceImpl extends BaseConnectorDiscoveryServiceImpl {

    private static final String BPNL_PREFIX = "bpnl";

    private final BdrsClient bdrsClient;

    public BpnlConnectorDiscoveryServiceImpl(
            BdrsClient bdrsClient,
            EdcHttpClient httpClient,
            DidResolverRegistry didResolver,
            ObjectMapper mapper,
            CacheConfig cacheConfig,
            Monitor monitor) {
        super(httpClient, didResolver, mapper,
                List.of(Dsp2025Constants.V_2025_1_VERSION), cacheConfig, monitor);
        this.bdrsClient = bdrsClient;
    }

    @Override
    public CompletableFuture<JsonArray> discoverConnectors(ConnectorDiscoveryRequest request) {
        return super.discoverConnectors(new ConnectorDiscoveryRequest(
                mapToDid(request.counterPartyId()), request.knownConnectors()));
    }

    @Override
    protected VersionParameters createVersionParameterForProtocolVersion(
            String counterPartyId, String versionAddress, String version) {
        if (Dsp2025Constants.V_2025_1_VERSION.equals(version)) {
            return new VersionParameters(mapToDid(counterPartyId), versionAddress, Dsp2025Constants.V_2025_1_VERSION);
        }
        return null;
    }

    private String mapToDid(String identifier) {
        return extractType(identifier)
                .map(t -> {
                    return switch (t) {
                        case DID_PREFIX -> identifier;
                        case BPNL_PREFIX -> bdrsClient.resolveDid(identifier);
                        default -> null;
                    };
                })
                .orElseThrow(() -> new InvalidRequestException("No did found for identifier %s".formatted(identifier)));
    }

    private Optional<String> extractType(String identifier) {
        return Optional.ofNullable(identifier)
                .map(String::toLowerCase)
                .filter(i -> i.startsWith(DID_PREFIX) || i.startsWith(BPNL_PREFIX))
                .map(i -> {
                    if (i.startsWith(DID_PREFIX)) {
                        return DID_PREFIX;
                    }
                    return BPNL_PREFIX;
                });
    }
}
