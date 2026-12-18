/********************************************************************************
 * Copyright (c) 2024 Bayerische Motoren Werke Aktiengesellschaft (BMW AG)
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
 ********************************************************************************/

package org.eclipse.tractusx.edc.tests.transfer;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import jakarta.json.JsonObject;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates;
import org.eclipse.edc.connector.dataplane.spi.DataFlowStates;
import org.eclipse.edc.connector.dataplane.spi.store.DataPlaneStore;
import org.eclipse.edc.policy.model.Operator;
import org.eclipse.edc.spi.security.Vault;
import org.eclipse.tractusx.edc.tests.ParticipantAwareTest;
import org.eclipse.tractusx.edc.tests.RuntimeAwareTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static jakarta.json.Json.createObjectBuilder;
import static java.time.Duration.ofSeconds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcessStates.COMPLETED;
import static org.eclipse.edc.jsonld.spi.JsonLdKeywords.TYPE;
import static org.eclipse.edc.spi.constants.CoreConstants.EDC_NAMESPACE;
import static org.eclipse.tractusx.edc.tests.helpers.PolicyHelperFunctions.FRAMEWORK_AGREEMENT_LITERAL;
import static org.eclipse.tractusx.edc.tests.helpers.PolicyHelperFunctions.bpnPolicy;
import static org.eclipse.tractusx.edc.tests.helpers.PolicyHelperFunctions.frameworkPolicy;
import static org.eclipse.tractusx.edc.tests.helpers.PolicyHelperFunctions.legacyFrameworkPolicy;
import static org.eclipse.tractusx.edc.tests.participant.TractusxParticipantBase.ASYNC_TIMEOUT;

/**
 * Base tests for Provider PUSH scenario
 */
public abstract class ProviderPushBaseTest implements ParticipantAwareTest, RuntimeAwareTest {

    public static final String MOCK_BACKEND_REMOTE_HOST = "localhost";
    public static final String MOCK_BACKEND_SOURCE_PATH = "/mock/api/provider";
    public static final String MOCK_BACKEND_DESTINATION_PATH = "/mock/api/consumer";
    public static final Duration POLL_DELAY = ofSeconds(3);

    @RegisterExtension
    static WireMockExtension server = WireMockExtension.newInstance()
            .options(wireMockConfig().bindAddress(MOCK_BACKEND_REMOTE_HOST).dynamicPort())
            .build();

    @Test
    void httpPushDataTransfer() {
        var sourceUrl = createMockHttpDataUrl(MOCK_BACKEND_SOURCE_PATH);
        var destinationUrl = createMockHttpDataUrl(MOCK_BACKEND_DESTINATION_PATH);

        var assetId = UUID.randomUUID().toString();
        Map<String, Object> dataAddress = Map.of(
                "name", "transfer-test",
                "baseUrl", sourceUrl,
                "type", "HttpData",
                "contentType", "application/json");
        provider().createAsset(assetId, Map.of(), dataAddress);
        var accessPolicyId = provider().createPolicyDefinition(bpnPolicy(consumer().getBpn()));
        var policyId = provider().createPolicyDefinition(frameworkPolicy(FRAMEWORK_AGREEMENT_LITERAL, Operator.EQ, "DataExchangeGovernance:1.0", "use"));
        provider().createContractDefinition(assetId, "def-1", accessPolicyId, policyId);

        var destination = httpDataAddress(destinationUrl);
        var transferProcessId = consumer()
                .requestAssetFrom(assetId, provider())
                .withDestination(destination)
                .withTransferType("HttpData-PUSH")
                .execute();

        await().atMost(ASYNC_TIMEOUT).untilAsserted(() -> transferProcessIsInState(transferProcessId, COMPLETED));
        server.verify(anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_SOURCE_PATH)));
        server.verify(anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_DESTINATION_PATH)));
    }
    
    @Test
    void httpPushDataTransfer_withLegacyUsagePolicy() {
        var sourceUrl = createMockHttpDataUrl(MOCK_BACKEND_SOURCE_PATH);
        var destinationUrl = createMockHttpDataUrl(MOCK_BACKEND_DESTINATION_PATH);
        
        var assetId = UUID.randomUUID().toString();
        Map<String, Object> dataAddress = Map.of(
                "name", "transfer-test",
                "baseUrl", sourceUrl,
                "type", "HttpData",
                "contentType", "application/json");
        provider().createAsset(assetId, Map.of(), dataAddress);
        var accessPolicyId = provider().createPolicyDefinition(bpnPolicy(consumer().getBpn()));
        var policyId = provider().createPolicyDefinition(legacyFrameworkPolicy());
        provider().createContractDefinition(assetId, "def-1", accessPolicyId, policyId);
        
        var destination = httpDataAddress(destinationUrl);
        var transferProcessId = consumer()
                .requestAssetFrom(assetId, provider())
                .withDestination(destination)
                .withTransferType("HttpData-PUSH")
                .execute();
        
        await().atMost(ASYNC_TIMEOUT).untilAsserted(() -> transferProcessIsInState(transferProcessId, COMPLETED));
        server.verify(anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_SOURCE_PATH)));
        server.verify(anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_DESTINATION_PATH)));
    }

    @Test
    void httpPushDataTransfer_whenDestinationHasAuthCode_shouldSendAuthHeader() {
        var assetId = createHttpDataAsset(createMockHttpDataUrl(MOCK_BACKEND_SOURCE_PATH));
        var destinationUrl = createMockHttpDataUrl(MOCK_BACKEND_DESTINATION_PATH);

        var destination = httpDataAddress(destinationUrl, Map.of("authKey", "Authorization", "authCode", "consumer-token"));
        var transferProcessId = consumer()
                .requestAssetFrom(assetId, provider())
                .withDestination(destination)
                .withTransferType("HttpData-PUSH")
                .execute();

        await().atMost(ASYNC_TIMEOUT).untilAsserted(() -> transferProcessIsInState(transferProcessId, COMPLETED));
        server.verify(anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_DESTINATION_PATH))
                .withHeader("Authorization", equalTo("consumer-token")));
    }

    @Test
    void httpPushDataTransfer_whenDestinationHasSecretName_shouldTerminateWithoutCallingDestination() {
        var assetId = createHttpDataAsset(createMockHttpDataUrl(MOCK_BACKEND_SOURCE_PATH));
        var destinationUrl = createMockHttpDataUrl(MOCK_BACKEND_DESTINATION_PATH);
        var secretName = "provider-secret-" + UUID.randomUUID();
        providerRuntime().getService(Vault.class).storeSecret(secretName, "provider-secret-value");

        var destination = httpDataAddress(destinationUrl, Map.of("authKey", "Authorization", "secretName", secretName));
        var transferProcessId = consumer()
                .requestAssetFrom(assetId, provider())
                .withDestination(destination)
                .withTransferType("HttpData-PUSH")
                .execute();

        consumer().awaitTransferToBeInState(transferProcessId, TransferProcessStates.TERMINATED);
        var providerTransferProcessId = consumer().getTransferProcessField(transferProcessId, "correlationId");
        assertThat(provider().getTransferProcessField(providerTransferProcessId, "errorDetail"))
                .contains("'authCode' property is missing in the destination");
        server.verify(0, anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_DESTINATION_PATH)));
    }

    @Test
    void httpPushNonFiniteDataTransfer() {
        var sourceUrl = createMockHttpDataUrl(MOCK_BACKEND_SOURCE_PATH);
        var destinationUrl = createMockHttpDataUrl(MOCK_BACKEND_DESTINATION_PATH);

        var assetId = UUID.randomUUID().toString();
        Map<String, Object> dataAddress = Map.of(
                "name", "transfer-test",
                "baseUrl", sourceUrl,
                "type", "HttpData",
                "contentType", "application/json",
                "isNonFinite", "true");
        provider().createAsset(assetId, Map.of(), dataAddress);
        var accessPolicyId = provider().createPolicyDefinition(bpnPolicy(consumer().getBpn()));
        var contractPolicyId = provider().createPolicyDefinition(frameworkPolicy(Map.of(), "use"));
        provider().createContractDefinition(assetId, "def-1", accessPolicyId, contractPolicyId);

        var destination = httpDataAddress(destinationUrl);
        var consumerTransferProcessId = consumer()
                .requestAssetFrom(assetId, provider())
                .withDestination(destination)
                .withTransferType("HttpData-PUSH")
                .execute();

        consumer().awaitTransferToBeInState(consumerTransferProcessId, TransferProcessStates.STARTED);
        var providerTransferProcessId = consumer().getTransferProcessField(consumerTransferProcessId, "correlationId");

        // Reassert after 3 seconds
        waitAndAssert(
                POLL_DELAY,
                () -> transferProcessIsInState(consumerTransferProcessId, TransferProcessStates.STARTED),
                () -> dataFlowIsInState(providerTransferProcessId, DataFlowStates.STARTED));
        server.verify(anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_SOURCE_PATH)));
        server.verify(anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_DESTINATION_PATH)));

        provider().triggerDataTransfer(providerTransferProcessId);

        waitAndAssert(
                POLL_DELAY,
                () -> transferProcessIsInState(consumerTransferProcessId, TransferProcessStates.STARTED),
                () -> dataFlowIsInState(providerTransferProcessId, DataFlowStates.STARTED));

        server.verify(2, anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_SOURCE_PATH)));
        server.verify(2, anyRequestedFor(urlPathEqualTo(MOCK_BACKEND_DESTINATION_PATH)));

        consumer().terminateTransfer(consumerTransferProcessId);
        consumer().awaitTransferToBeInState(consumerTransferProcessId, TransferProcessStates.TERMINATED);
        await().atMost(ASYNC_TIMEOUT)
                .untilAsserted(() -> dataFlowIsInState(providerTransferProcessId, DataFlowStates.TERMINATED));
    }

    private void waitAndAssert(Duration duration, Runnable... assertions) {
        await().pollDelay(duration).atMost(ASYNC_TIMEOUT).untilAsserted(() -> Stream.of(assertions).forEach(Runnable::run));
    }

    private void transferProcessIsInState(String transferProcessId, TransferProcessStates state) {
        assertThat(consumer().getTransferProcessState(transferProcessId)).isEqualTo(state.name());
    }

    private void dataFlowIsInState(String dataFlowId, DataFlowStates state) {
        var dataflow = providerRuntime().getService(DataPlaneStore.class).findById(dataFlowId);
        assertThat(dataflow.getState()).isEqualTo(state.code());
    }

    private String createMockHttpDataUrl(String path) {
        server.stubFor(any(urlPathEqualTo(path))
                .willReturn(ok()));
        return "http://%s:%d%s".formatted(MOCK_BACKEND_REMOTE_HOST, server.getPort(), path);
    }

    private String createHttpDataAsset(String sourceUrl) {
        var assetId = UUID.randomUUID().toString();
        Map<String, Object> dataAddress = Map.of(
                "name", "transfer-test",
                "baseUrl", sourceUrl,
                "type", "HttpData",
                "contentType", "application/json");
        provider().createAsset(assetId, Map.of(), dataAddress);
        var accessPolicyId = provider().createPolicyDefinition(bpnPolicy(consumer().getBpn()));
        var policyId = provider().createPolicyDefinition(frameworkPolicy(FRAMEWORK_AGREEMENT_LITERAL, Operator.EQ, "DataExchangeGovernance:1.0", "use"));
        provider().createContractDefinition(assetId, "def-1", accessPolicyId, policyId);
        return assetId;
    }

    private JsonObject httpDataAddress(String baseUrl) {
        return httpDataAddress(baseUrl, Map.of());
    }

    private JsonObject httpDataAddress(String baseUrl, Map<String, String> additionalProperties) {
        var properties = createObjectBuilder()
                .add(EDC_NAMESPACE + "baseUrl", baseUrl);
        additionalProperties.forEach((key, value) -> properties.add(EDC_NAMESPACE + key, value));
        return createObjectBuilder()
                .add(TYPE, EDC_NAMESPACE + "DataAddress")
                .add(EDC_NAMESPACE + "type", "HttpData")
                .add(EDC_NAMESPACE + "properties", properties.build())
                .build();
    }

}
