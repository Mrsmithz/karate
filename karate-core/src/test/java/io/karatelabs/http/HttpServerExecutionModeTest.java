/*
 * The MIT License
 *
 * Copyright 2025 Karate Labs Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package io.karatelabs.http;

import io.karatelabs.core.SslUtils;
import io.karatelabs.common.ResourceType;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpServerExecutionModeTest {

    @Test
    void nettyModeRunsHandlerOnEventLoop() throws Exception {
        AtomicReference<String> threadName = new AtomicReference<>();
        HttpServer server = HttpServer.start(0, null, request -> {
            threadName.set(Thread.currentThread().getName());
            return text("ok");
        }, new HttpServerOptions().executionMode(HttpServerExecutionMode.NETTY_EVENT_LOOP));
        try {
            get("http://localhost:" + server.getPort(), HttpClient.Version.HTTP_1_1, null);
            assertTrue(threadName.get().startsWith("http-worker-"), threadName.get());
        } finally {
            server.stopAndWait();
        }
    }

    @Test
    void virtualThreadModeRunsHandlerOnVirtualThread() throws Exception {
        AtomicReference<Boolean> virtual = new AtomicReference<>(false);
        HttpServer server = HttpServer.start(0, null, request -> {
            virtual.set(Thread.currentThread().isVirtual());
            return text("ok");
        }, new HttpServerOptions().executionMode(HttpServerExecutionMode.VIRTUAL_THREAD));
        try {
            get("http://localhost:" + server.getPort(), HttpClient.Version.HTTP_1_1, null);
            assertTrue(virtual.get());
        } finally {
            server.stopAndWait();
        }
    }

    @Test
    void httpsPrefersHttp2() throws Exception {
        HttpServer server = HttpServer.start(0, SslUtils.generateNettySslContext(true), request -> text("ok"),
                new HttpServerOptions()
                        .http2(true)
                        .executionMode(HttpServerExecutionMode.NETTY_EVENT_LOOP));
        try {
            java.net.http.HttpResponse<String> response = get("https://localhost:" + server.getPort(),
                    HttpClient.Version.HTTP_2, trustAll());
            assertEquals(HttpClient.Version.HTTP_2, response.version());
        } finally {
            server.stopAndWait();
        }
    }

    @Test
    void httpsFallsBackToHttp11() throws Exception {
        HttpServer server = HttpServer.start(0, SslUtils.generateNettySslContext(true), request -> text("ok"),
                new HttpServerOptions()
                        .http2(true)
                        .executionMode(HttpServerExecutionMode.NETTY_EVENT_LOOP));
        try {
            java.net.http.HttpResponse<String> response = get("https://localhost:" + server.getPort(),
                    HttpClient.Version.HTTP_1_1, trustAll());
            assertEquals(HttpClient.Version.HTTP_1_1, response.version());
        } finally {
            server.stopAndWait();
        }
    }

    private static HttpResponse text(String body) {
        HttpResponse response = new HttpResponse();
        response.setBody(body, ResourceType.TEXT);
        return response;
    }

    private static java.net.http.HttpResponse<String> get(String url, HttpClient.Version version, SSLContext sslContext) throws Exception {
        HttpClient.Builder client = HttpClient.newBuilder()
                .version(version)
                .connectTimeout(Duration.ofSeconds(10));
        if (sslContext != null) {
            client.sslContext(sslContext);
        }
        return client.build().send(java.net.http.HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .build(), BodyHandlers.ofString());
    }

    private static SSLContext trustAll() throws Exception {
        TrustManager[] trustManagers = new TrustManager[]{
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trustManagers, new SecureRandom());
        return context;
    }

}
