package com.crypto.collector.client.spi;

import com.crypto.common.entity.TradeEvent;

import java.util.List;
import java.util.function.Consumer;

/**
 * 交易所连接器 SPI（Service Provider Interface）
 * <p>
 * 定义所有交易所接入适配器必须实现的最小契约，包括：
 * <ul>
 *   <li>连接管理：{@link #connect()}、{@link #disconnect()}</li>
 *   <li>订阅管理：{@link #subscribe(List, Consumer)}</li>
 *   <li>状态查询：{@link #isOpen()}、{@link #isClosed()}</li>
 *   <li>元信息：{@link #getExchangeName()}、{@link #getSubscribedSymbols()}</li>
 * </ul>
 *
 * <h3>设计意图（LT1）</h3>
 * <p>
 * 当前三个 WebSocket 客户端（OKX / Binance / Bybit）各自继承
 * {@code org.java_websocket.client.WebSocketClient}，导致接入层与
 * 具体传输实现强耦合。引入本接口后：
 * <ol>
 *   <li>新交易所只需实现本接口，注册为 Spring Bean，无需修改
 *       {@code DataCollectorService}；</li>
 *   <li>可以统一进行连接健康检查和重连调度；</li>
 *   <li>方便编写单元测试时注入 Mock 实现。</li>
 * </ol>
 * </p>
 *
 * <h3>使用示例</h3>
 * <pre>{@code
 * ExchangeConnector connector = new OkxConnectorAdapter(uri, List.of("BTC-USDT"), handler);
 * connector.connect();
 * // ... system running ...
 * connector.disconnect();
 * }</pre>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
public interface ExchangeConnector {

    /**
     * 返回交易所名称（小写），如 {@code "okx"}、{@code "binance"}、{@code "bybit"}。
     *
     * @return 交易所唯一标识符，与数据源 DQ 评分键一致
     */
    String getExchangeName();

    /**
     * 返回当前实例订阅的标准化交易对列表（如 {@code ["BTC-USDT", "ETH-USDT"]}）。
     *
     * @return 不可变快照
     */
    List<String> getSubscribedSymbols();

    /**
     * 建立 WebSocket 连接并阻塞直到握手完成或超时。
     *
     * @throws Exception 握手失败、URI 非法或线程中断
     */
    void connect() throws Exception;

    /**
     * 订阅指定交易对的实时成交流，并注册消息回调。
     * <p>
     * 通常在 {@link #connect()} 成功返回后由实现类的 {@code onOpen} 回调自动调用；
     * 也可以在重连后手动调用以重新激活订阅。
     * </p>
     *
     * @param symbols        需要订阅的标准化交易对列表
     * @param tradeHandler   实时成交事件回调
     */
    void subscribe(List<String> symbols, Consumer<TradeEvent> tradeHandler);

    /**
     * 优雅关闭 WebSocket 连接，释放心跳线程等相关资源。
     *
     * @throws Exception 关闭过程中发生错误
     */
    void disconnect() throws Exception;

    /**
     * 返回连接是否已建立并处于可收发消息的状态。
     *
     * @return {@code true} 表示连接就绪
     */
    boolean isOpen();

    /**
     * 返回连接是否已完全关闭（包括主动关闭和异常断开）。
     *
     * @return {@code true} 表示连接已关闭，需要重建
     */
    boolean isClosed();

    /**
     * 发送原始 WebSocket 消息文本（用于心跳 Ping 或自定义命令）。
     *
     * @param message 待发送的文本消息
     */
    void sendMessage(String message);

    /**
     * 返回最近一次成功接收消息的时间戳（Unix 毫秒）。
     * 用于外部检测数据源是否 stale。
     *
     * @return 最近接收时间，若从未接收则返回 0
     */
    long getLastMessageTimestampMs();
}
