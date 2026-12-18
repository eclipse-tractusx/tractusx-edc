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

package org.eclipse.tractusx.edc.policy.cx.common;

import org.eclipse.edc.participant.spi.ParticipantAgent;
import org.eclipse.edc.policy.model.Action;
import org.eclipse.edc.policy.model.AndConstraint;
import org.eclipse.edc.policy.model.AtomicConstraint;
import org.eclipse.edc.policy.model.Duty;
import org.eclipse.edc.policy.model.LiteralExpression;
import org.eclipse.edc.policy.model.Operator;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.policy.model.Prohibition;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.tractusx.edc.policy.cx.TestParticipantAgentPolicyContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.policy.model.OdrlNamespace.ODRL_SCHEMA;
import static org.eclipse.tractusx.edc.edr.spi.CoreConstants.CX_POLICY_2025_09_NS;
import static org.eclipse.tractusx.edc.edr.spi.CoreConstants.CX_POLICY_NS;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class LegacyNamespacePolicyValidatorTest {

    private final Monitor monitor = mock();
    private final LegacyNamespacePolicyValidator<TestParticipantAgentPolicyContext> validator = new LegacyNamespacePolicyValidator<>(monitor);
    private final TestParticipantAgentPolicyContext context = new TestParticipantAgentPolicyContext(mock(ParticipantAgent.class));

    @ParameterizedTest
    @ValueSource(strings = {
            CX_POLICY_2025_09_NS + "FrameworkAgreement",
            CX_POLICY_2025_09_NS + "UsagePurpose",
            "https://w3id.org/edc/v0.0.1/ns/inForceDate"
    })
    void apply_shouldPass_whenNoLegacyConstraint(String leftOperand) {
        var policy = Policy.Builder.newInstance()
                .permission(permission(constraint(leftOperand)))
                .build();

        assertThat(validator.apply(policy, context)).isTrue();
        assertThat(context.hasProblems()).isFalse();
        verify(monitor, never()).warning(anyString());
    }

    @Test
    void apply_shouldPass_whenPolicyIsEmpty() {
        assertThat(validator.apply(Policy.Builder.newInstance().build(), context)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            CX_POLICY_NS + "FrameworkAgreement",
            CX_POLICY_NS + "UsagePurpose",
            CX_POLICY_NS + "ContractReference"
    })
    void apply_shouldDeny_whenPermissionHasLegacyConstraint(String leftOperand) {
        var policy = Policy.Builder.newInstance()
                .permission(permission(constraint(leftOperand)))
                .build();

        assertThat(validator.apply(policy, context)).isFalse();
        assertThat(context.getProblems()).singleElement().asString().contains(leftOperand);
        verify(monitor).warning(contains(leftOperand));
    }

    @Test
    void apply_shouldDeny_whenLegacyConstraintIsNestedInLogicalConstraint() {
        var andConstraint = AndConstraint.Builder.newInstance()
                .constraint(constraint(CX_POLICY_2025_09_NS + "FrameworkAgreement"))
                .constraint(constraint(CX_POLICY_NS + "UsagePurpose"))
                .build();
        var policy = Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance().action(use()).constraint(andConstraint).build())
                .build();

        assertThat(validator.apply(policy, context)).isFalse();
        assertThat(context.getProblems()).singleElement().asString()
                .contains(CX_POLICY_NS + "UsagePurpose")
                .doesNotContain(CX_POLICY_2025_09_NS + "FrameworkAgreement");
    }

    @Test
    void apply_shouldDeny_whenDutyOfPermissionHasLegacyConstraint() {
        var duty = Duty.Builder.newInstance().action(use()).constraint(constraint(CX_POLICY_NS + "ContractReference")).build();
        var policy = Policy.Builder.newInstance()
                .permission(Permission.Builder.newInstance().action(use()).duty(duty).build())
                .build();

        assertThat(validator.apply(policy, context)).isFalse();
    }

    @Test
    void apply_shouldDeny_whenProhibitionOrObligationHasLegacyConstraint() {
        var prohibitionPolicy = Policy.Builder.newInstance()
                .prohibition(Prohibition.Builder.newInstance().action(use()).constraint(constraint(CX_POLICY_NS + "Membership")).build())
                .build();
        var obligationPolicy = Policy.Builder.newInstance()
                .duty(Duty.Builder.newInstance().action(use()).constraint(constraint(CX_POLICY_NS + "Dismantler")).build())
                .build();

        assertThat(validator.apply(prohibitionPolicy, context)).isFalse();
        assertThat(validator.apply(obligationPolicy, context)).isFalse();
    }

    private static Permission permission(AtomicConstraint constraint) {
        return Permission.Builder.newInstance().action(use()).constraint(constraint).build();
    }

    private static AtomicConstraint constraint(String leftOperand) {
        return AtomicConstraint.Builder.newInstance()
                .leftExpression(new LiteralExpression(leftOperand))
                .operator(Operator.EQ)
                .rightExpression(new LiteralExpression("value"))
                .build();
    }

    private static Action use() {
        return Action.Builder.newInstance().type(ODRL_SCHEMA + "use").build();
    }
}
