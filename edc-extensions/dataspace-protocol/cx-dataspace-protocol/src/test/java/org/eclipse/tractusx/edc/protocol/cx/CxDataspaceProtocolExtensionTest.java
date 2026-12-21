/*
 * Copyright (c) 2025 Cofinity-X GmbH
 * Copyright (c) 2026 SAP SE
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

package org.eclipse.tractusx.edc.protocol.cx;

import org.eclipse.edc.boot.system.injection.ObjectFactory;
import org.eclipse.edc.junit.extensions.DependencyInjectionExtension;
import org.eclipse.edc.participantcontext.single.spi.SingleParticipantContextSupplier;
import org.eclipse.edc.participantcontext.spi.types.ParticipantContext;
import org.eclipse.edc.spi.result.ServiceResult;
import org.eclipse.edc.spi.system.ServiceExtensionContext;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.protocol.dsp.spi.type.Dsp2025Constants.DATASPACE_PROTOCOL_HTTP_V_2025_1;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(DependencyInjectionExtension.class)
class CxDataspaceProtocolExtensionTest {

    private final String did = "did:web:participant";

    private final SingleParticipantContextSupplier participantContextSupplier = mock();

    @BeforeEach
    void setup(ServiceExtensionContext context) {
        context.registerService(SingleParticipantContextSupplier.class, participantContextSupplier);
        when(context.getConfig()).thenReturn(ConfigFactory.fromMap(Map.of("tractusx.edc.participant.bpn", "bpn")));
        when(participantContextSupplier.get()).thenReturn(ServiceResult.success(
                ParticipantContext.Builder.newInstance().participantContextId("participantContextId").identity(did).build()));
    }

    @Test
    void participantIdentityResolver_shouldResolveParticipantContextIdentity(ObjectFactory factory) {
        var resolver = factory.constructInstance(CxDataspaceProtocolExtension.class).participantIdentityResolver();

        assertThat(resolver.getParticipantId("participantContextId", DATASPACE_PROTOCOL_HTTP_V_2025_1)).isEqualTo(did);
    }
}
