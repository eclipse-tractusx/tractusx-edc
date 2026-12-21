/********************************************************************************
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
 * Assisted-By: Claude Code (claude-opus-5-5)
 ********************************************************************************/

package org.eclipse.tractusx.edc.tests.policy;

import org.eclipse.edc.connector.controlplane.policy.spi.PolicyDefinition;
import org.eclipse.edc.connector.controlplane.policy.spi.store.PolicyDefinitionStore;
import org.eclipse.edc.jsonld.spi.JsonLd;
import org.eclipse.edc.junit.annotations.EndToEndTest;
import org.eclipse.edc.junit.extensions.RuntimeExtension;
import org.eclipse.edc.policy.model.Action;
import org.eclipse.edc.policy.model.AtomicConstraint;
import org.eclipse.edc.policy.model.LiteralExpression;
import org.eclipse.edc.policy.model.Operator;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.policy.model.PolicyType;
import org.eclipse.tractusx.edc.tests.participant.TransferParticipant;
import org.eclipse.tractusx.edc.tests.runtimes.PostgresExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiationStates.TERMINATED;
import static org.eclipse.edc.policy.model.OdrlNamespace.ODRL_SCHEMA;
import static org.eclipse.tractusx.edc.edr.spi.CoreConstants.CX_POLICY_NS;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.CONSUMER_BPN;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.CONSUMER_DID;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.CONSUMER_NAME;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.DSP_2025;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.DSP_2025_PATH;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.PROVIDER_BPN;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.PROVIDER_DID;
import static org.eclipse.tractusx.edc.tests.TestRuntimeConfiguration.PROVIDER_NAME;
import static org.eclipse.tractusx.edc.tests.helpers.PolicyHelperFunctions.emptyPolicy;
import static org.eclipse.tractusx.edc.tests.participant.TractusxParticipantBase.ASYNC_TIMEOUT;
import static org.eclipse.tractusx.edc.tests.runtimes.Runtimes.pgRuntime;

@EndToEndTest
public class LegacyPolicyEndToEndTest {

    private static final TransferParticipant CONSUMER = TransferParticipant.Builder.newInstance()
            .name(CONSUMER_NAME)
            .id(CONSUMER_DID)
            .bpn(CONSUMER_BPN)
            .protocol(DSP_2025, DSP_2025_PATH)
            .build();

    private static final TransferParticipant PROVIDER = TransferParticipant.Builder.newInstance()
            .name(PROVIDER_NAME)
            .id(PROVIDER_DID)
            .bpn(PROVIDER_BPN)
            .protocol(DSP_2025, DSP_2025_PATH)
            .build();

    @RegisterExtension
    @Order(0)
    private static final PostgresExtension POSTGRES = new PostgresExtension(CONSUMER.getName(), PROVIDER.getName());

    @RegisterExtension
    private static final RuntimeExtension CONSUMER_RUNTIME = pgRuntime(CONSUMER, POSTGRES);

    @RegisterExtension
    private static final RuntimeExtension PROVIDER_RUNTIME = pgRuntime(PROVIDER, POSTGRES);

    @BeforeEach
    void setup() {
        CONSUMER.setJsonLd(CONSUMER_RUNTIME.getService(JsonLd.class));
    }

    /**
     * A contract policy of a Jupiter offer, with constraints of the legacy Catena-X policy namespace, is stored directly,
     * because the Management API no longer accepts it. Without the legacy policy check, its constraints would be ignored
     * and the negotiation would succeed.
     */
    @Test
    @DisplayName("Negotiation is terminated when the stored contract policy uses the legacy Catena-X policy namespace")
    void negotiation_shouldBeTerminated_whenContractPolicyUsesLegacyNamespace() {
        var assetId = UUID.randomUUID().toString();
        PROVIDER.createAsset(assetId);
        var accessPolicyId = PROVIDER.createPolicyDefinition(emptyPolicy());
        var legacyContractPolicyId = UUID.randomUUID().toString();
        PROVIDER_RUNTIME.getService(PolicyDefinitionStore.class).create(PolicyDefinition.Builder.newInstance()
                .id(legacyContractPolicyId)
                .participantContextId(PROVIDER.getParticipantContextId())
                .policy(legacyUsagePolicy())
                .build());
        PROVIDER.createContractDefinition(assetId, UUID.randomUUID().toString(), accessPolicyId, legacyContractPolicyId);

        var negotiationId = CONSUMER.initContractNegotiation(PROVIDER, assetId);

        await().atMost(ASYNC_TIMEOUT).untilAsserted(() ->
                assertThat(CONSUMER.getContractNegotiationState(negotiationId)).isEqualTo(TERMINATED.name()));
    }

    private static Policy legacyUsagePolicy() {
        return Policy.Builder.newInstance()
                .type(PolicyType.SET)
                .permission(Permission.Builder.newInstance()
                        .action(Action.Builder.newInstance().type(ODRL_SCHEMA + "use").build())
                        .constraint(constraint(CX_POLICY_NS + "FrameworkAgreement", "DataExchangeGovernance:1.0"))
                        .constraint(constraint(CX_POLICY_NS + "UsagePurpose", "cx.core.digitalTwinRegistry:1"))
                        .build())
                .build();
    }

    private static AtomicConstraint constraint(String leftOperand, String rightOperand) {
        return AtomicConstraint.Builder.newInstance()
                .leftExpression(new LiteralExpression(leftOperand))
                .operator(Operator.EQ)
                .rightExpression(new LiteralExpression(rightOperand))
                .build();
    }
}
