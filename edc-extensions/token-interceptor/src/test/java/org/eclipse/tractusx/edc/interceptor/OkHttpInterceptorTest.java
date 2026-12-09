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
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.Buffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OkHttpInterceptorTest {

    private static final MediaType JSON = MediaType.parse("application/json");
    private static final String DSP_08_MESSAGE = """
            {
              "@context": {
                "dspace": "https://w3id.org/dspace/v0.8/"
              },
              "@type": "dspace:CatalogRequestMessage"
            }
            """;
    private static final String DSP_2025_MESSAGE = """
            {
              "@context": [
                "https://w3id.org/dspace/2025/1/context.jsonld",
                "https://w3id.org/catenax/2025/9/policy/context.jsonld"
              ],
              "@type": "CatalogRequestMessage"
            }
            """;

    private final Interceptor.Chain chain = mock();
    private final Response response = mock();

    private OkHttpInterceptor interceptor;

    @BeforeEach
    void setUp() throws IOException {
        interceptor = new OkHttpInterceptor();
        when(chain.proceed(any())).thenReturn(response);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://example.com/api/v1/dsp/catalog/request",
            "http://example.com/api/v1/dsp/negotiations/request",
            "http://example.com/api/v1/dsp/negotiations/id/termination",
            "http://example.com/api/v1/dsp/transfers/request",
            "http://example.com/api/v1/dsp/transfers/id/completion"
    })
    void intercept_whenDsp08Message_shouldStripBearerPrefix(String url) throws IOException {
        var request = post(url, DSP_08_MESSAGE, "Bearer token123");

        var forwarded = intercept(request);

        assertThat(forwarded.header(HttpHeaders.AUTHORIZATION)).isEqualTo("token123");
        assertThat(bodyOf(forwarded)).isEqualTo(DSP_08_MESSAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // Tractus-X EDC
            "http://example.com/api/v1/dsp/2025-1/catalog/request",
            "http://example.com/api/v1/dsp/2025-1/negotiations/request",
            // EDC 1.0 dataspace profiles: /api/dsp/<participant context>/<profile name>
            "http://example.com/api/dsp/plain/2025-1/transfers/request",
            "http://example.com/api/dsp/plain/tractusx/catalog/request",
            "http://example.com/api/dsp/plain/catena-x/negotiations/id/agreement/verification",
            "http://example.com/api/dsp/plain/tractusx/transfers/id/start",
            // no profile segment at all
            "http://example.com/api/dsp/catalog/request"
    })
    void intercept_whenDsp2025Message_shouldKeepBearerPrefix_whateverTheProfileName(String url) throws IOException {
        var request = post(url, DSP_2025_MESSAGE, "Bearer token123");

        var forwarded = intercept(request);

        assertThat(forwarded.header(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer token123");
        assertThat(bodyOf(forwarded)).isEqualTo(DSP_2025_MESSAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://example.com/api/v1/dsp/catalog/datasets/asset-1",
            "http://example.com/api/v1/dsp/2025-1/catalog/datasets/asset-1",
            "http://example.com/api/dsp/plain/tractusx/catalog/datasets/asset-1",
            "http://example.com/api/v1/dsp/.well-known/dspace-version"
    })
    void intercept_whenNoBody_shouldNotModifyRequest(String url) throws IOException {
        var request = new Request.Builder().url(url).header(HttpHeaders.AUTHORIZATION, "Bearer token123").build();
        when(chain.request()).thenReturn(request);

        interceptor.intercept(chain);

        verify(chain).proceed(same(request));
    }

    @Test
    void intercept_whenNoDspPath_shouldNotModifyRequest() throws IOException {
        var request = post("http://example.com/api/credentials/presentations/query", DSP_08_MESSAGE, "Bearer token123");
        when(chain.request()).thenReturn(request);

        interceptor.intercept(chain);

        verify(chain).proceed(same(request));
    }

    @Test
    void intercept_whenNonBearerToken_shouldNotModifyRequest() throws IOException {
        var request = post("http://example.com/api/v1/dsp/catalog/request", DSP_08_MESSAGE, "Basic token123");
        when(chain.request()).thenReturn(request);

        interceptor.intercept(chain);

        verify(chain).proceed(same(request));
    }

    @Test
    void intercept_whenNoAuthHeader_shouldNotModifyRequest() throws IOException {
        var request = new Request.Builder()
                .url("http://example.com/api/v1/dsp/catalog/request")
                .post(RequestBody.create(DSP_08_MESSAGE, JSON))
                .build();
        when(chain.request()).thenReturn(request);

        interceptor.intercept(chain);

        verify(chain).proceed(same(request));
    }

    private Request intercept(Request request) throws IOException {
        when(chain.request()).thenReturn(request);
        interceptor.intercept(chain);
        var captor = ArgumentCaptor.forClass(Request.class);
        verify(chain).proceed(captor.capture());
        return captor.getValue();
    }

    private static Request post(String url, String body, String authorization) {
        return new Request.Builder()
                .url(url)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .post(RequestBody.create(body, JSON))
                .build();
    }

    private static String bodyOf(Request request) throws IOException {
        var buffer = new Buffer();
        request.body().writeTo(buffer);
        return buffer.readUtf8();
    }
}
