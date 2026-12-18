/*
 * Copyright (c) 2026 Volkswagen AG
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

package org.eclipse.tractusx.edc.catalog;

import org.eclipse.edc.connector.controlplane.asset.spi.index.AssetIndex;
import org.eclipse.edc.connector.controlplane.contract.spi.offer.store.ContractDefinitionStore;
import org.eclipse.edc.connector.controlplane.contract.spi.types.offer.ContractDefinition;
import org.eclipse.edc.connector.controlplane.policy.spi.PolicyDefinition;
import org.eclipse.edc.connector.controlplane.policy.spi.store.PolicyDefinitionStore;
import org.eclipse.edc.connector.controlplane.store.sql.assetindex.SqlAssetIndex;
import org.eclipse.edc.connector.controlplane.store.sql.assetindex.schema.postgres.PostgresDialectStatements;
import org.eclipse.edc.connector.controlplane.store.sql.contractdefinition.SqlContractDefinitionStore;
import org.eclipse.edc.connector.controlplane.store.sql.policydefinition.store.SqlPolicyDefinitionStore;
import org.eclipse.edc.json.JacksonTypeManager;
import org.eclipse.edc.junit.annotations.PostgresqlIntegrationTest;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.sql.QueryExecutor;
import org.eclipse.edc.sql.testfixtures.PostgresqlStoreSetupExtension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.junit.testfixtures.TestUtils.getResourceFileContentAsString;
import static org.eclipse.tractusx.edc.tests.testcontainer.PostgresContainerManager.getPostgresTestContainerName;

@PostgresqlIntegrationTest
class AccessPolicyResolutionIntegrationTest {

    @RegisterExtension
    static final PostgresqlStoreSetupExtension EXTENSION = new PostgresqlStoreSetupExtension(getPostgresTestContainerName());

    private static final String PARTICIPANT_CONTEXT_ID = "participant-context";
    private static final String OTHER_PARTICIPANT_CONTEXT_ID = "other-participant-context";

    private AssetIndex assetIndex;
    private PolicyDefinitionStore policyDefinitionStore;
    private ContractDefinitionStore contractDefinitionStore;
    private CatalogRequestQueryManager queryManager;

    @BeforeEach
    void setUp(QueryExecutor queryExecutor) {
        var mapper = new JacksonTypeManager().getMapper();
        assetIndex = new SqlAssetIndex(EXTENSION.getDataSourceRegistry(), EXTENSION.getDatasourceName(), EXTENSION.getTransactionContext(),
                mapper, new PostgresDialectStatements(), queryExecutor);
        policyDefinitionStore = new SqlPolicyDefinitionStore(EXTENSION.getDataSourceRegistry(), EXTENSION.getDatasourceName(),
                EXTENSION.getTransactionContext(), mapper,
                new org.eclipse.edc.connector.controlplane.store.sql.policydefinition.store.schema.postgres.PostgresDialectStatements(),
                queryExecutor);
        contractDefinitionStore = new SqlContractDefinitionStore(EXTENSION.getDataSourceRegistry(), EXTENSION.getDatasourceName(), EXTENSION.getTransactionContext(),
                new org.eclipse.edc.connector.controlplane.store.sql.contractdefinition.schema.postgres.PostgresDialectStatements(),
                mapper, queryExecutor);

        queryManager = new CatalogRequestQueryManager(EXTENSION.getDataSourceRegistry(), EXTENSION.getDatasourceName(), EXTENSION.getTransactionContext(),
                mapper, queryExecutor, new WrappedAssetStatements(),
                new org.eclipse.edc.connector.controlplane.store.sql.policydefinition.store.schema.postgres.PostgresDialectStatements());

        EXTENSION.runQuery(getResourceFileContentAsString("asset-index-schema.sql"));
        EXTENSION.runQuery(getResourceFileContentAsString("policy-definition-schema.sql"));
        EXTENSION.runQuery(getResourceFileContentAsString("contract-definition-schema.sql"));
        EXTENSION.runQuery(getResourceFileContentAsString("migrations/connector/V1_10_0__Add_CatalogFunctions.sql"));
    }

    @AfterEach
    void tearDown() {
        EXTENSION.runQuery("DROP TABLE edc_asset, edc_contract_definitions, edc_policydefinitions CASCADE");
    }

    @Test
    void queryAccessPolicies_shouldReturnEmptyList_whenNoPoliciesAndContractDefinitionsExist() {
        var accessPolicies = queryManager.queryAccessPolicies(PARTICIPANT_CONTEXT_ID);

        assertThat(accessPolicies).isEmpty();
    }

    @Test
    void queryAccessPolicies_shouldNotReturnPolicy_whenNotReferencedByAnyContractDefinition() {
        storePolicy("unreferenced-policy", PARTICIPANT_CONTEXT_ID);

        var accessPolicies = queryManager.queryAccessPolicies(PARTICIPANT_CONTEXT_ID);

        assertThat(accessPolicies).isEmpty();
    }

    @Test
    void queryAccessPolicies_shouldReturnAccessPolicy_whenReferencedByContractDefinitionOfParticipantContext() {
        var accessPolicyId = "access-policy";

        storePolicy(accessPolicyId, PARTICIPANT_CONTEXT_ID);
        storePolicy("contract-policy", PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("definition", accessPolicyId, "contract-policy", PARTICIPANT_CONTEXT_ID);

        var accessPolicies = queryManager.queryAccessPolicies(PARTICIPANT_CONTEXT_ID);

        assertThat(accessPolicies)
                .extracting(PolicyDefinition::getId)
                .containsExactly(accessPolicyId);
    }

    @Test
    void queryAccessPolicies_shouldNotReturnAccessPolicy_whenReferencedByContractDefinitionOfOtherParticipantContext() {
        storePolicy("access-policy", OTHER_PARTICIPANT_CONTEXT_ID);
        storePolicy("contract-policy", OTHER_PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("definition", "access-policy", "contract-policy", OTHER_PARTICIPANT_CONTEXT_ID);

        var accessPolicies = queryManager.queryAccessPolicies(PARTICIPANT_CONTEXT_ID);

        assertThat(accessPolicies).isEmpty();
    }

    @Test
    void queryAccessPolicies_shouldReturnOnlyAccessPoliciesReferencedByContractDefinitionsOfParticipantContext() {
        var accessPolicyId1 = "access-policy-1";
        var accessPolicyId2 = "access-policy-2";

        storePolicy(accessPolicyId1, PARTICIPANT_CONTEXT_ID);
        storePolicy(accessPolicyId2, PARTICIPANT_CONTEXT_ID);
        storePolicy("contract-policy", PARTICIPANT_CONTEXT_ID);
        storePolicy("other-access-policy-1", OTHER_PARTICIPANT_CONTEXT_ID);
        storePolicy("other-access-policy-2", OTHER_PARTICIPANT_CONTEXT_ID);
        storePolicy("other-contract-policy", OTHER_PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("definition-1", accessPolicyId1, "contract-policy", PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("definition-2", accessPolicyId2, "contract-policy", PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("other-definition-1", "other-access-policy-1", "other-contract-policy", OTHER_PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("other-definition-2", "other-access-policy-2", "other-contract-policy", OTHER_PARTICIPANT_CONTEXT_ID);

        var accessPolicies = queryManager.queryAccessPolicies(PARTICIPANT_CONTEXT_ID);

        assertThat(accessPolicies)
                .extracting(PolicyDefinition::getId)
                .containsExactlyInAnyOrder(accessPolicyId1, accessPolicyId2);
    }

    @Test
    void queryAccessPolicies_shouldReturnAccessPolicyOnce_whenReferencedByMultipleContractDefinitions() {
        var accessPolicyId = "access-policy";

        storePolicy(accessPolicyId, PARTICIPANT_CONTEXT_ID);
        storePolicy("contract-policy", PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("definition-1", accessPolicyId, "contract-policy", PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("definition-2", accessPolicyId, "contract-policy", PARTICIPANT_CONTEXT_ID);

        var accessPolicies = queryManager.queryAccessPolicies(PARTICIPANT_CONTEXT_ID);

        assertThat(accessPolicies)
                .extracting(PolicyDefinition::getId)
                .containsExactly(accessPolicyId);
    }

    @Test
    void queryAccessPolicies_shouldNotReturnContractPolicy() {
        var contractPolicyId = "contract-policy";

        storePolicy("access-policy", PARTICIPANT_CONTEXT_ID);
        storePolicy(contractPolicyId, PARTICIPANT_CONTEXT_ID);
        storeContractDefinition("definition", "access-policy", contractPolicyId, PARTICIPANT_CONTEXT_ID);

        var accessPolicies = queryManager.queryAccessPolicies(PARTICIPANT_CONTEXT_ID);

        assertThat(accessPolicies)
                .extracting(PolicyDefinition::getId)
                .doesNotContain(contractPolicyId);
    }

    private void storePolicy(String id, String participantContextId) {
        var policyDefinition = PolicyDefinition.Builder.newInstance()
                .id(id)
                .participantContextId(participantContextId)
                .policy(Policy.Builder.newInstance().build())
                .build();
        assertThat(policyDefinitionStore.create(policyDefinition).succeeded()).isTrue();
    }

    private void storeContractDefinition(String id, String accessPolicyId, String contractPolicyId, String participantContextId) {
        var contractDefinition = ContractDefinition.Builder.newInstance()
                .id(id)
                .participantContextId(participantContextId)
                .accessPolicyId(accessPolicyId)
                .contractPolicyId(contractPolicyId)
                .build();
        assertThat(contractDefinitionStore.save(contractDefinition).succeeded()).isTrue();
    }
}
