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

package org.eclipse.edc.connector.dataplane.http.params;

import org.eclipse.edc.connector.dataplane.http.params.decorators.BaseCommonHttpParamsDecorator;
import org.eclipse.edc.connector.dataplane.http.params.decorators.BaseSinkHttpParamsDecorator;
import org.eclipse.edc.connector.dataplane.http.params.decorators.BaseSourceHttpParamsDecorator;
import org.eclipse.edc.connector.dataplane.http.spi.HttpDataAddress;
import org.eclipse.edc.connector.dataplane.http.spi.HttpParamsDecorator;
import org.eclipse.edc.connector.dataplane.http.spi.HttpRequestParams;
import org.eclipse.edc.connector.dataplane.http.spi.HttpRequestParamsProvider;
import org.eclipse.edc.spi.security.Vault;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.spi.types.domain.transfer.DataFlowStartMessage;

import java.util.ArrayList;
import java.util.List;

public class HttpRequestParamsProviderImpl implements HttpRequestParamsProvider {

    private final List<HttpParamsDecorator> sourceDecorators = new ArrayList<>();
    private final List<HttpParamsDecorator> sinkDecorators = new ArrayList<>();

    public HttpRequestParamsProviderImpl(Vault vault, TypeManager typeManager) {
        registerSinkDecorator(new BaseCommonHttpParamsDecorator(null, typeManager));
        registerSourceDecorator(new BaseCommonHttpParamsDecorator(vault, typeManager));
        registerSourceDecorator(new BaseSourceHttpParamsDecorator());
        registerSinkDecorator(new BaseSinkHttpParamsDecorator());
    }

    @Override
    public void registerSourceDecorator(HttpParamsDecorator decorator) {
        sourceDecorators.add(decorator);
    }

    @Override
    public void registerSinkDecorator(HttpParamsDecorator decorator) {
        sinkDecorators.add(decorator);
    }

    @Override
    public HttpRequestParams provideSourceParams(DataFlowStartMessage request) {
        var params = HttpRequestParams.Builder.newInstance();
        var address = HttpDataAddress.Builder.newInstance().copyFrom(request.getSourceDataAddress()).build();
        sourceDecorators.forEach(decorator -> decorator.decorate(request, address, params));
        return params.build();
    }

    @Override
    public HttpRequestParams provideSinkParams(DataFlowStartMessage request) {
        var params = HttpRequestParams.Builder.newInstance();
        var address = HttpDataAddress.Builder.newInstance().copyFrom(request.getDestinationDataAddress()).build();
        sinkDecorators.forEach(decorator -> decorator.decorate(request, address, params));
        return params.build();
    }

}
