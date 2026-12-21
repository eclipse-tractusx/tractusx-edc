/********************************************************************************
 * Copyright (c) 2023 Bayerische Motoren Werke Aktiengesellschaft (BMW AG)
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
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
 * Assisted-By: Claude Code (claude-fable-5-2)
 ********************************************************************************/

package org.eclipse.edc.connector.dataplane.http.params.decorators;

import org.eclipse.edc.connector.dataplane.http.spi.HttpDataAddress;
import org.eclipse.edc.connector.dataplane.http.spi.HttpParamsDecorator;
import org.eclipse.edc.connector.dataplane.http.spi.HttpRequestParams;
import org.eclipse.edc.spi.EdcException;
import org.eclipse.edc.spi.security.Vault;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Optional;

import static java.lang.String.format;

public class BaseCommonHttpParamsDecorator implements HttpParamsDecorator {

    @Nullable
    private final Vault vault;
    private final TypeManager typeManager;

    /**
     * Pass {@code null} as vault for sinks. A destination address can be set by the counterparty, so resolving its
     * {@code secretName} from the local vault would send any vault secret to a foreign endpoint.
     */
    public BaseCommonHttpParamsDecorator(@Nullable Vault vault, TypeManager typeManager) {
        this.vault = vault;
        this.typeManager = typeManager;
    }

    @Override
    public HttpRequestParams.Builder decorate(DataFlowStartMessage request, HttpDataAddress address, HttpRequestParams.Builder params) {
        var requestId = request.getId();
        var baseUrl = Optional.ofNullable(address.getBaseUrl())
                .orElseThrow(() -> new EdcException(format("DataFlowRequest %s: 'baseUrl' property is missing in HttpDataAddress", requestId)));

        Optional.ofNullable(address.getAuthKey())
                .ifPresent(authKey -> params.header(authKey, extractAuthCode(requestId, address)));

        return params
                .baseUrl(baseUrl)
                .headers(address.getAdditionalHeaders());
    }

    /**
     * Extract auth token for accessing data source API.
     * <p>
     * First check the token is directly hardcoded within the data source.
     * If not then use the secret to resolve it from the vault.
     * In the vault the token could be stored directly as a string or in an object within the "token" field (look at the
     * "oauth2-provision" extension for details.)
     * <p>
     * Sinks have no vault, because their address comes from the counterparty. So they must set {@code authCode} directly.
     *
     * @param requestId request identifier
     * @param address   address of the data source
     * @return Secret to be used for authentication.
     */
    private String extractAuthCode(String requestId, HttpDataAddress address) {
        var secret = address.getAuthCode();
        if (secret != null) {
            return secret;
        }

        if (vault == null) {
            throw new EdcException(format("DataFlowRequest %s: 'authCode' property is missing in the destination HttpDataAddress. " +
                    "Destination addresses must set 'authCode' directly, 'secretName' is not resolved from the vault for destinations", requestId));
        }

        var secretName = address.getSecretName();
        if (secretName == null) {
            throw new EdcException(format("DataFlowRequest %s: 'secretName' property is missing in HttpDataAddress", requestId));
        }

        var value = vault.resolveSecret(secretName);

        return Optional.ofNullable(value)
                .map(it -> getTokenFromJson(it, requestId).orElse(it))
                .orElseThrow(() -> new EdcException(format("DataFlowRequest %s: no secret found in vault with name %s", requestId, secretName)));
    }

    private Optional<String> getTokenFromJson(String value, String requestId) {
        Map<?, ?> map;
        try {
            map = typeManager.readValue(value, Map.class);
        } catch (Exception e) {
            return Optional.empty();
        }

        var token = map.get("token");
        if (token == null) {
            throw new EdcException(format("DataFlowRequest %s: Field 'token' not found in the secret serialized as json: %s", requestId, value));
        } else {
            return Optional.of(token.toString());
        }
    }
}
