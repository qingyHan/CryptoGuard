package com.crypto.collector.service;

import com.crypto.collector.client.BinanceDepthWebSocketClient;
import com.crypto.collector.config.DepthCollectorProperties;
import com.crypto.common.entity.DepthEvent;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 盘口深度采集服务（独立于 trade 主链路 DataCollectorService）。
 * <p>
 * 订阅 Binance 部分深度组合流（{@code <symbol>@depth{levels}@{speed}ms}），按
 * {@code maxStreamsPerConnection} 分组建连，每条快照交 {@link DepthEventProcessor} 写
 * Redis + 发 Kafka。无状态部分簿推流——断线/丢消息不污染数据，重连后下一条快照自然恢复。
 * </p>
 *
 * <p>设计取舍：<b>故意不接入 DataCollectorService 的 1300 行 leadership/endpoint/重连机器</b>，
 * 而是自带轻量巡检重连，把 depth 作为可独立开关（{@code crypto.collector.depth.enabled}）的
 * 旁路能力，避免动到稳定的 trade 主链路。leadership gate 经
 * {@link #setLeadershipGate} 由 DataCollectorService 注入，写入侧（DepthEventProcessor）据此 fencing。</p>
 *
 */
@Slf4j
@Service
public class DepthCollectorService {

    private final DepthCollectorProperties props;
    private final SymbolMappingClient symbolMappingClient;
    private final DepthEventProcessor depthEventProcessor;

    private final List<BinanceDepthWebSocketClient> clients = new CopyOnWriteArrayList<>();
    private final java.util.Map<BinanceDepthWebSocketClient, List<String>> symbolsByClient = new ConcurrentHashMap<>();
    private ScheduledExecutorService monitor;

    /** 便于单测注入伪客户端工厂。 */
    private volatile DepthClientFactory clientFactory = BinanceDepthWebSocketClient::new;

    public DepthCollectorService(DepthCollectorProperties props,
                                 SymbolMappingClient symbolMappingClient,
                                 DepthEventProcessor depthEventProcessor) {
        this.props = props;
        this.symbolMappingClient = symbolMappingClient;
        this.depthEventProcessor = depthEventProcessor;
    }

    /** 由 DataCollectorService 注入与 trade 链路一致的 leadership fencing。 */
    public void setLeadershipGate(Supplier<Boolean> activeSupplier) {
        depthEventProcessor.setLeadershipGate(activeSupplier);
    }

    void setClientFactory(DepthClientFactory factory) {
        if (factory != null) {
            this.clientFactory = factory;
        }
    }

    /**
     * 在 ApplicationReadyEvent（所有 @PostConstruct 完成后）启动，确保
     * DataCollectorService.init() 已注入 leadership gate，消除"gate 未设置即开始写"的竞态窗口。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!props.isEnabled()) {
            log.info("Depth collector disabled (crypto.collector.depth.enabled=false)");
            return;
        }
        if (!isAllowedEndpoint(props.getBinanceWsBaseUrl())) {
            log.error("Depth collector disabled: Binance regional endpoint is not accepted as the global Binance source: {}",
                    props.getBinanceWsBaseUrl());
            return;
        }
        List<String> sourceSymbols = resolveSourceSymbols();
        if (sourceSymbols.isEmpty()) {
            log.warn("Depth collector enabled but no symbols resolved; nothing to subscribe");
            return;
        }
        connectAll(sourceSymbols);

        monitor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "depth-collector-monitor");
            t.setDaemon(true);
            return t;
        });
        long interval = Math.max(5000, props.getMonitorIntervalMs());
        monitor.scheduleWithFixedDelay(this::reconnectClosed, interval, interval, TimeUnit.MILLISECONDS);
        log.info("Depth collector started: {} symbols, {} connection(s)", sourceSymbols.size(), clients.size());
    }

    @PreDestroy
    public void stop() {
        if (monitor != null) {
            monitor.shutdownNow();
        }
        for (BinanceDepthWebSocketClient c : clients) {
            try {
                c.close();
            } catch (Exception failure) {
                log.debug("Best-effort depth client close failed: type={}",
                        failure.getClass().getSimpleName());
            }
        }
        clients.clear();
        symbolsByClient.clear();
    }

    // ── internals ──────────────────────────────────────────────────────────────

    private List<String> resolveSourceSymbols() {
        // 显式配置优先（归一化 symbol → 转交易所源 symbol 形态：去连字符大写）
        if (props.getSymbols() != null && !props.getSymbols().isEmpty()) {
            return props.getSymbols().stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(s -> s.replace("-", "").toUpperCase(Locale.ROOT))
                    .distinct()
                    .collect(Collectors.toList());
        }
        // 回落：SymbolMappingClient 的 binance 源 symbol 全集
        return new ArrayList<>(new LinkedHashSet<>(symbolMappingClient.getSourceSymbols("binance")));
    }

    private void connectAll(List<String> sourceSymbols) {
        for (List<String> group : partition(sourceSymbols, Math.max(1, props.getMaxStreamsPerConnection()))) {
            connectGroup(group);
        }
    }

    private void connectGroup(List<String> group) {
        if (group.isEmpty()) {
            return;
        }
        try {
            URI uri = new URI(buildCombinedStreamUrl(group));
            Consumer<DepthEvent> handler = depthEventProcessor::process;
            BinanceDepthWebSocketClient client = clientFactory.create(uri, group, handler);
            client.connect(); // 非阻塞；失败由巡检重连
            clients.add(client);
            symbolsByClient.put(client, List.copyOf(group));
            log.info("Depth connecting group of {} symbols", group.size());
        } catch (Exception e) {
            log.warn("Depth connect failed for group {}: {}", group, e.getMessage());
        }
    }

    private void reconnectClosed() {
        try {
            List<BinanceDepthWebSocketClient> closedClients = clients.stream()
                    .filter(c -> !c.isOpen())
                    .toList();
            if (closedClients.isEmpty()) {
                return;
            }
            log.info("Depth monitor: detected {} closed connection(s), reconnecting affected groups",
                    closedClients.size());
            for (BinanceDepthWebSocketClient c : closedClients) {
                List<String> group = symbolsByClient.remove(c);
                clients.remove(c);
                try {
                    c.close();
                } catch (Exception closeError) {
                    log.debug("Depth client close failed during reconnect: type={}",
                            closeError.getClass().getSimpleName());
                }
                if (group != null && !group.isEmpty()) {
                    connectGroup(group);
                }
            }
        } catch (Exception e) {
            log.warn("Depth monitor reconnect error: {}", e.getMessage());
        }
    }

    /** wss://host/stream?streams=btcusdt@depth20@100ms/ethusdt@depth20@100ms */
    String buildCombinedStreamUrl(List<String> sourceSymbols) {
        String suffix = "@depth" + props.getLevels() + "@" + props.getUpdateSpeedMs() + "ms";
        String streams = sourceSymbols.stream()
                .map(s -> s.toLowerCase(Locale.ROOT) + suffix)
                .collect(Collectors.joining("/"));
        String base = props.getBinanceWsBaseUrl();
        if (!isAllowedEndpoint(base)) {
            throw new IllegalArgumentException("unsupported Binance depth endpoint");
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/stream?streams=" + streams;
    }

    private boolean isAllowedEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(endpoint.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (!("ws".equalsIgnoreCase(scheme) || "wss".equalsIgnoreCase(scheme))
                    || host == null || host.isBlank()) {
                return false;
            }
            return !host.equalsIgnoreCase("binance.us") && !host.endsWith(".binance.us");
        } catch (IllegalArgumentException invalidUri) {
            return false;
        }
    }

    static List<List<String>> partition(List<String> items, int size) {
        List<List<String>> groups = new ArrayList<>();
        for (int i = 0; i < items.size(); i += size) {
            groups.add(new ArrayList<>(items.subList(i, Math.min(i + size, items.size()))));
        }
        return groups;
    }

    int activeConnectionCount() {
        return (int) clients.stream().filter(BinanceDepthWebSocketClient::isOpen).count();
    }

    /** 客户端工厂（单测可注入伪实现，避免真实外连）。 */
    @FunctionalInterface
    public interface DepthClientFactory {
        BinanceDepthWebSocketClient create(URI uri, List<String> sourceSymbols, Consumer<DepthEvent> handler);
    }
}
