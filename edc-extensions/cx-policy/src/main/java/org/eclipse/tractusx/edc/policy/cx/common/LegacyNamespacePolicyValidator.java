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

import org.eclipse.edc.policy.engine.spi.PolicyContext;
import org.eclipse.edc.policy.engine.spi.PolicyValidatorRule;
import org.eclipse.edc.policy.model.AtomicConstraint;
import org.eclipse.edc.policy.model.Constraint;
import org.eclipse.edc.policy.model.Duty;
import org.eclipse.edc.policy.model.LiteralExpression;
import org.eclipse.edc.policy.model.MultiplicityConstraint;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.policy.model.Policy;
import org.eclipse.edc.policy.model.Prohibition;
import org.eclipse.edc.policy.model.Rule;
import org.eclipse.edc.spi.monitor.Monitor;

import java.util.List;
import java.util.stream.Stream;

import static org.eclipse.tractusx.edc.edr.spi.CoreConstants.CX_POLICY_2025_09_NS;
import static org.eclipse.tractusx.edc.edr.spi.CoreConstants.CX_POLICY_NS;

/**
 * Denies policies with constraints of the legacy Catena-X policy namespace ({@code https://w3id.org/catenax/policy/}),
 * which are no longer evaluated. Such constraints can remain in stored contract policies of Jupiter offers. Without this
 * check, the policy engine would drop them because they are not bound to the scope, and grant the policy without them.
 */
public class LegacyNamespacePolicyValidator<C extends PolicyContext> implements PolicyValidatorRule<C> {

    private final Monitor monitor;

    public LegacyNamespacePolicyValidator(Monitor monitor) {
        this.monitor = monitor;
    }

    @Override
    public Boolean apply(Policy policy, C context) {
        var legacyLeftOperands = Stream.<List<? extends Rule>>of(policy.getPermissions(), policy.getProhibitions(), policy.getObligations())
                .<Rule>flatMap(List::stream)
                .flatMap(this::leftOperands)
                .filter(leftOperand -> leftOperand.startsWith(CX_POLICY_NS))
                .distinct()
                .toList();

        if (legacyLeftOperands.isEmpty()) {
            return true;
        }

        var message = "Policy denied in scope '%s': the constraints %s use the legacy Catena-X policy namespace '%s', which is no longer supported. Use '%s' instead."
                .formatted(context.scope(), legacyLeftOperands, CX_POLICY_NS, CX_POLICY_2025_09_NS);
        monitor.warning(message);
        context.reportProblem(message);
        return false;
    }

    private Stream<String> leftOperands(Rule rule) {
        return Stream.concat(
                rule.getConstraints().stream().flatMap(this::leftOperands),
                nestedRules(rule).flatMap(this::leftOperands));
    }

    private Stream<? extends Rule> nestedRules(Rule rule) {
        if (rule instanceof Permission permission) {
            return permission.getDuties().stream();
        }
        if (rule instanceof Prohibition prohibition) {
            return prohibition.getRemedies().stream();
        }
        if (rule instanceof Duty duty) {
            return duty.getConsequences().stream();
        }
        return Stream.empty();
    }

    private Stream<String> leftOperands(Constraint constraint) {
        if (constraint instanceof AtomicConstraint atomicConstraint && atomicConstraint.getLeftExpression() instanceof LiteralExpression literal) {
            return Stream.of(literal.asString());
        }
        if (constraint instanceof MultiplicityConstraint multiplicityConstraint) {
            return multiplicityConstraint.getConstraints().stream().flatMap(this::leftOperands);
        }
        return Stream.empty();
    }
}
