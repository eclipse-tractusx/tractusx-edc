/********************************************************************************
 * Copyright (c) 2021 Microsoft Corporation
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

package org.eclipse.edc.connector.dataplane.http.pipeline;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class StringRequestBodySupplierTest {


    @Test
    void verifyExceptionThrownIfNullBody() {
        assertThatExceptionOfType(NullPointerException.class).isThrownBy(() -> new StringRequestBodySupplier(null));
    }

    @Test
    void verifySuccessSupply() throws IOException {
        var body = "Test body";
        var supplier = new StringRequestBodySupplier(body);

        try (var is = supplier.get()) {
            assertThat(new String(is.readAllBytes())).isEqualTo(body);
        }
    }
}