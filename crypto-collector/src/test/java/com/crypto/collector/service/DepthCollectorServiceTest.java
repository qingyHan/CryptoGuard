package com.crypto.collector.service;

import com.crypto.collector.config.DepthCollectorProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DepthCollectorService 纯函数单测（URL 构建 / 分组），不触发真实连接。
 */
class DepthCollectorServiceTest {

    private DepthCollectorService service(DepthCollectorProperties props) {
        return new DepthCollectorService(props, null, null);
    }

    @Test
    void buildsCombinedStreamUrl_lowercaseWithLevelsAndSpeed() {
        DepthCollectorProperties props = new DepthCollectorProperties();
        props.setBinanceWsBaseUrl("wss://stream.binance.com:9443");
        props.setLevels(20);
        props.setUpdateSpeedMs(100);

        String url = service(props).buildCombinedStreamUrl(List.of("BTCUSDT", "ETHUSDT"));

        assertThat(url).isEqualTo(
                "wss://stream.binance.com:9443/stream?streams="
                + "btcusdt@depth20@100ms/ethusdt@depth20@100ms");
    }

    @Test
    void buildUrl_trimsTrailingSlashOnBase() {
        DepthCollectorProperties props = new DepthCollectorProperties();
        props.setBinanceWsBaseUrl("wss://host/");
        props.setLevels(5);
        props.setUpdateSpeedMs(1000);

        String url = service(props).buildCombinedStreamUrl(List.of("BTCUSDT"));

        assertThat(url).isEqualTo("wss://host/stream?streams=btcusdt@depth5@1000ms");
    }

    @Test
    void partition_splitsByMaxSize() {
        List<List<String>> groups = DepthCollectorService.partition(
                List.of("A", "B", "C", "D", "E"), 2);
        assertThat(groups).hasSize(3);
        assertThat(groups.get(0)).containsExactly("A", "B");
        assertThat(groups.get(1)).containsExactly("C", "D");
        assertThat(groups.get(2)).containsExactly("E");
    }

    @Test
    void rejectsRegionalBinanceEndpointInsteadOfRelabelingItAsGlobalSource() {
        DepthCollectorProperties props = new DepthCollectorProperties();
        props.setBinanceWsBaseUrl("wss://stream.binance.us:9443");

        assertThatThrownBy(() -> service(props).buildCombinedStreamUrl(List.of("BTCUSDT")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported Binance depth endpoint");
    }
}
