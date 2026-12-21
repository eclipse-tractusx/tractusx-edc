/********************************************************************************
 * Copyright (c) 2020,2021 Microsoft Corporation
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

plugins {
    `java-library`
    `java-test-fixtures`
}

// Tractus-X variant of EDC's `data-plane-http` module (EDC 0.18.2), using the same package and class names.
// The upstream module is excluded from the data-plane runtime so this one is the only copy on the classpath.
// Keep the class set and public API identical to the EDC version being replaced.
configurations.all {
    exclude(group = "org.eclipse.edc", module = "data-plane-http")
}

dependencies {
    api(libs.edc.spi.http)
    api(libs.edc.spi.dataplane.dataplane)
    api(libs.edc.spi.dataplane.http)
    implementation(libs.edc.lib.util)
    implementation(libs.edc.dpf.util)

    testImplementation(libs.edc.junit)
    testImplementation(libs.edc.core.runtime)
    testImplementation(libs.edc.dpf.core)
    testImplementation(libs.edc.ext.jsonld)
    testImplementation(libs.restAssured)
    testImplementation(libs.wiremock)

    testImplementation(testFixtures(libs.edc.lib.http))
    testImplementation(testFixtures(libs.edc.spi.dataplane.dataplane))
}
