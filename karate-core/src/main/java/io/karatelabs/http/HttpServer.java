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

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.cors.CorsConfig;
import io.netty.handler.codec.http.cors.CorsConfigBuilder;
import io.netty.handler.codec.http.cors.CorsHandler;
import io.karatelabs.common.ThreadUtils;
import io.netty.handler.codec.http2.Http2FrameCodecBuilder;
import io.netty.handler.codec.http2.Http2MultiplexHandler;
import io.netty.handler.codec.http2.Http2StreamFrameToHttpObjectCodec;
import io.netty.handler.ssl.ApplicationProtocolNames;
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler;
import io.netty.handler.ssl.SslContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

public class HttpServer {

    static final Logger logger = LoggerFactory.getLogger(HttpServer.class);
    private static final Set<HttpServer> ACTIVE_SERVERS = ConcurrentHashMap.newKeySet();

    public static void shutdownAll() {
        if (ACTIVE_SERVERS.isEmpty()) {
            return;
        }
        logger.info("shutting down {} active server(s)", ACTIVE_SERVERS.size());
        for (HttpServer server : ACTIVE_SERVERS) {
            server.stopAsync();
        }
        ACTIVE_SERVERS.clear();
    }

    private final EventLoopGroup bossGroup;
    private final EventLoopGroup workerGroup;
    private final Channel channel;
    private final int port;
    private final SslContext sslContext;
    private final HttpServerOptions options;
    private final ExecutorService requestExecutor;

    final Function<HttpRequest, HttpResponse> handler;
    final SseHandler sseHandler;
    final WsHandler wsHandler;

    public static HttpServer start(int port, Function<HttpRequest, HttpResponse> handler) {
        return new HttpServer(port, null, handler, null, null, new HttpServerOptions());
    }

    public static HttpServer start(int port, Function<HttpRequest, HttpResponse> handler, SseHandler sseHandler) {
        return new HttpServer(port, null, handler, sseHandler, null, new HttpServerOptions());
    }

    public static HttpServer start(int port, SslContext sslContext, Function<HttpRequest, HttpResponse> handler) {
        return new HttpServer(port, sslContext, handler, null, null, new HttpServerOptions());
    }

    public static HttpServer start(int port, SslContext sslContext, Function<HttpRequest, HttpResponse> handler, SseHandler sseHandler) {
        return new HttpServer(port, sslContext, handler, sseHandler, null, new HttpServerOptions());
    }

    public static HttpServer start(int port, Function<HttpRequest, HttpResponse> handler, SseHandler sseHandler, WsHandler wsHandler) {
        return new HttpServer(port, null, handler, sseHandler, wsHandler, new HttpServerOptions());
    }

    public static HttpServer start(int port, SslContext sslContext, Function<HttpRequest, HttpResponse> handler, SseHandler sseHandler, WsHandler wsHandler) {
        return new HttpServer(port, sslContext, handler, sseHandler, wsHandler, new HttpServerOptions());
    }

    public static HttpServer start(int port, SslContext sslContext, Function<HttpRequest, HttpResponse> handler, HttpServerOptions options) {
        return new HttpServer(port, sslContext, handler, null, null, options);
    }

    public static HttpServer start(int port, SslContext sslContext, Function<HttpRequest, HttpResponse> handler, SseHandler sseHandler, WsHandler wsHandler, HttpServerOptions options) {
        return new HttpServer(port, sslContext, handler, sseHandler, wsHandler, options);
    }

    public boolean isSsl() {
        return sslContext != null;
    }

    public int getPort() {
        return port;
    }

    public void waitSync() {
        try {
            channel.closeFuture().sync();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void stopAndWait() {
        stopAsync();
        try {
            bossGroup.terminationFuture().sync();
            workerGroup.terminationFuture().sync();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while shutting down HTTP server", e);
        }
        logger.debug("stop: shutdown complete");
    }

    public void stopAsync() {
        ACTIVE_SERVERS.remove(this);
        logger.debug("stop: shutting down");
        if (requestExecutor != null) {
            requestExecutor.shutdownNow();
        }
        bossGroup.shutdownGracefully();
        workerGroup.shutdownGracefully();
    }

    private HttpServer(int requestedPort, SslContext sslContext, Function<HttpRequest, HttpResponse> handler, SseHandler sseHandler, WsHandler wsHandler, HttpServerOptions options) {
        this.handler = handler;
        this.sseHandler = sseHandler;
        this.wsHandler = wsHandler;
        this.sslContext = sslContext;
        this.options = options == null ? new HttpServerOptions() : options;
        requestExecutor = this.options.getExecutionMode() == HttpServerExecutionMode.VIRTUAL_THREAD
                ? Executors.newVirtualThreadPerTaskExecutor()
                : null;
        bossGroup = new MultiThreadIoEventLoopGroup(1, ThreadUtils.daemonFactory("http-boss-"), NioIoHandler.newFactory());
        workerGroup = new MultiThreadIoEventLoopGroup(ThreadUtils.daemonFactory("http-worker-"), NioIoHandler.newFactory());
        CorsConfig corsConfig = CorsConfigBuilder
                .forAnyOrigin().allowNullOrigin()
                .allowedRequestHeaders(HttpUtils.Header.keys())
                .allowedRequestMethods(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT,
                        HttpMethod.DELETE, HttpMethod.PATCH, HttpMethod.HEAD)
                .build();
        try {
            ServerBootstrap bootstrap = new ServerBootstrap();
            bootstrap.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<>() {
                        @Override
                        protected void initChannel(Channel c) {
                            ChannelPipeline p = c.pipeline();
                            if (sslContext != null) {
                                p.addLast(sslContext.newHandler(c.alloc()));
                                if (HttpServer.this.options.isHttp2()) {
                                    p.addLast(new AlpnHandler(corsConfig));
                                } else {
                                    configureHttp1(p, corsConfig);
                                }
                            } else {
                                configureHttp1(p, corsConfig);
                            }
                        }
                    });
            channel = bootstrap.bind(requestedPort).sync().channel();
            InetSocketAddress isa = (InetSocketAddress) channel.localAddress();
            port = isa.getPort();
            ACTIVE_SERVERS.add(this);
            String protocol = sslContext != null ? "https" : "http";
            logger.debug("{} server started on port: {}", protocol, port);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    void handle(ChannelHandlerContext ctx, HttpRequest request) {
        if (requestExecutor == null) {
            HttpServerHandler.writeResponse(ctx, handler.apply(request));
            return;
        }
        requestExecutor.submit(() -> {
            try {
                HttpResponse response = handler.apply(request);
                ctx.executor().execute(() -> HttpServerHandler.writeResponse(ctx, response));
            } catch (Exception e) {
                String message = e.getMessage();
                logger.error("http server error: {}", message);
                ctx.executor().execute(() -> ctx.writeAndFlush(HttpServerHandler.error(message)));
            }
        });
    }

    private void configureHttp1(ChannelPipeline p, CorsConfig corsConfig) {
        p.addLast(new HttpServerCodec());
        p.addLast(new HttpObjectAggregator(HttpUtils.MEGABYTE));
        p.addLast(new CorsHandler(corsConfig));
        p.addLast(new HttpServerHandler(this));
    }

    private void configureHttp2(ChannelPipeline p, CorsConfig corsConfig) {
        p.addLast(Http2FrameCodecBuilder.forServer().build());
        p.addLast(new Http2MultiplexHandler(new ChannelInitializer<>() {
            @Override
            protected void initChannel(Channel ch) {
                ch.pipeline().addLast(new Http2StreamFrameToHttpObjectCodec(true));
                ch.pipeline().addLast(new HttpObjectAggregator(HttpUtils.MEGABYTE));
                ch.pipeline().addLast(new CorsHandler(corsConfig));
                ch.pipeline().addLast(new HttpServerHandler(HttpServer.this));
            }
        }));
    }

    private class AlpnHandler extends ApplicationProtocolNegotiationHandler {

        private final CorsConfig corsConfig;

        AlpnHandler(CorsConfig corsConfig) {
            super(ApplicationProtocolNames.HTTP_1_1);
            this.corsConfig = corsConfig;
        }

        @Override
        protected void configurePipeline(ChannelHandlerContext ctx, String protocol) {
            if (ApplicationProtocolNames.HTTP_2.equals(protocol)) {
                configureHttp2(ctx.pipeline(), corsConfig);
                return;
            }
            if (ApplicationProtocolNames.HTTP_1_1.equals(protocol)) {
                configureHttp1(ctx.pipeline(), corsConfig);
                return;
            }
            throw new IllegalStateException("unsupported protocol: " + protocol);
        }

    }

}
