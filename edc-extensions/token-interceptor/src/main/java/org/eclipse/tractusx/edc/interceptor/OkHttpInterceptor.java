/********************************************************************************
 * Copyright (c) 2025 Cofinity-X GmbH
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

package org.eclipse.tractusx.edc.interceptor;

import jakarta.ws.rs.core.HttpHeaders;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.Buffer;
import org.eclipse.edc.protocol.dsp.catalog.http.api.CatalogApiPaths;
import org.eclipse.edc.protocol.dsp.negotiation.http.api.NegotiationApiPaths;
import org.eclipse.edc.protocol.dsp.transferprocess.http.api.TransferProcessApiPaths;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.eclipse.edc.protocol.dsp.catalog.http.api.CatalogApiPaths.CATALOG_REQUEST;
import static org.eclipse.edc.protocol.dsp.catalog.http.api.CatalogApiPaths.DATASET_REQUEST;
import static org.eclipse.edc.protocol.dsp.spi.type.Dsp08Constants.DSPACE_SCHEMA;

/**
 * Removes the {@code Bearer } prefix from the {@code Authorization} header of outgoing DSP 0.8 messages, for
 * counterparties that expect the bare token (DSP 0.8 connectors before Tractus-X EDC 0.10).
 * <p>
 * The DSP version is taken from the message itself: a DSP 0.8 message uses the {@code https://w3id.org/dspace/v0.8/}
 * namespace. The counterparty's URL is not used, because the path of a DSP 2025-1 endpoint depends on the
 * counterparty: {@code /2025-1} for Tractus-X EDC, {@code /<participant context>/<profile name>} for an EDC 1.0
 * dataspace profile with any name. Requests without a body (the dataset request) keep the prefix, which every
 * DSP 2025-1 endpoint expects.
 */
public class OkHttpInterceptor implements Interceptor {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final List<String> DSP_PATHS = List.of(
            CatalogApiPaths.BASE_PATH + CATALOG_REQUEST,
            CatalogApiPaths.BASE_PATH + DATASET_REQUEST,
            NegotiationApiPaths.BASE_PATH,
            TransferProcessApiPaths.BASE_PATH,
            "/.well-known/dspace-version");

    @Override
    public @NotNull Response intercept(Chain chain) throws IOException {
        var originalRequest = chain.request();
        var url = originalRequest.url().toString();
        var body = originalRequest.body();

        if (body == null || DSP_PATHS.stream().noneMatch(url::contains)) {
            return chain.proceed(originalRequest);
        }

        var authHeader = originalRequest.header(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            return chain.proceed(originalRequest);
        }

        // the body is read to find the DSP version, so the request gets a rebuilt one
        var contentType = body.contentType();
        var bytes = readBodyBytes(body);
        var builder = originalRequest.newBuilder()
                .method(originalRequest.method(), RequestBody.create(bytes, contentType));

        if (isDsp08Message(bytes, contentType)) {
            builder.header(HttpHeaders.AUTHORIZATION, authHeader.substring(BEARER_PREFIX.length()).trim());
        }

        return chain.proceed(builder.build());
    }

    private static boolean isDsp08Message(byte[] bytes, MediaType contentType) {
        return new String(bytes, resolveCharset(contentType)).contains(DSPACE_SCHEMA);
    }

    private static byte[] readBodyBytes(RequestBody body) throws IOException {
        var buffer = new Buffer();
        body.writeTo(buffer);
        return buffer.readByteArray();
    }

    private static Charset resolveCharset(MediaType contentType) {
        var charSet = (contentType != null) ? contentType.charset() : null;
        return (charSet != null) ? charSet : StandardCharsets.UTF_8;
    }
}
