# Kubernetes 网关

CryptoGuard 的 Kubernetes 入口使用 Gateway API。集群平台提供 Gateway API v1.6.1 和 Envoy Gateway v1.10.0，并在工作负载发布前应用本目录的 `gatewayclass.yaml`。Envoy Gateway v1.10 支持 Kubernetes v1.34 至 v1.37。安装后确认 `GatewayClass/crypto-envoy` 已被接受，控制器和数据面使用该版本的配套镜像。[官方安装说明](https://gateway.envoyproxy.io/v1.10/install/install-yaml/) [版本兼容矩阵](https://gateway.envoyproxy.io/news/releases/matrix/)

## 路由和网络角色

- `crypto/crypto-gateway` 的 HTTP 监听器重定向到 HTTPS。HTTPS 将公开 REST、研判 SSE 和 STOMP/SockJS 路径交给 API 服务，其他路径进入前端。前端 Nginx 对未匹配的 API 路径组返回 404。
- NetworkPolicy 使用默认控制器命名空间模式。数据面 Pod 位于 `envoy-gateway-system`，用 `owning-gateway-name=crypto-gateway` 与 `owning-gateway-namespace=crypto` 限定流量来源。若平台更改数据面放置模式，应同步调整该策略并复验。Collector 和认知侧车从各自 Pod 直连内部 API，应用仍验证服务身份。
- 部署集群须使用能够执行 Kubernetes NetworkPolicy 的 CNI。发布前分别验证授权 Pod 可访问 API、其他 Pod 被拒绝，覆盖 Service 和 Pod 目标。
- 网关的 HTTPS 应用路由使用一小时流空闲上限。研判应用继续管控整轮工作期限，网关没有为该请求增加独立的总时限。

## TLS 证书

- Dev 从同命名空间的 `crypto-tls` Secret 读取 `crypto.local` 的 TLS 证书，由开发环境提供。
- Stage 和 prod 由各自 overlay 声明 `Certificate`，沿用现有 `letsencrypt-prod` ClusterIssuer 和各自的 TLS Secret 名称。渲染工具继续接收 `STAGE_INGRESS_HOST`、`CRYPTO_INGRESS_HOST`；这些变量设置公开域名。
- 平台可使用 DNS-01 或 Gateway HTTP-01。后者须启用 cert-manager 的 Gateway API 功能，令 `gatewayHTTPRoute.parentRefs` 指向 `crypto/crypto-gateway` 的 `http` 监听器，并使用 `ClusterIP` solver Service。仓库允许本项目 Gateway 数据面连接有 HTTP-01 solver 标签的 Pod 的 TCP 8089。平台应核对签发、续期及证书就绪状态。[cert-manager HTTP-01 配置](https://cert-manager.io/docs/configuration/acme/http01/)

## 迁移和回退

1. 安装平台组件，发布前端镜像及对应摘要。若旧站点仍承接流量，迁移窗口的 NetworkPolicy 必须同时保留旧入口来源和新 Gateway 来源，由发布环境单独管理。
2. 保留现用 TLS Secret。若已有同名证书由旧 Ingress 的 ingress-shim 管理，先停止旧 Ingress 对该证书的管理并交接所有权，再应用 overlay 的显式证书，避免删除旧 Ingress 时回收现用证书。[cert-manager 资源所有权](https://cert-manager.io/docs/devops-tips/backup/)
3. 核对 Gateway 已接受路由并生成地址，实际检查 TLS、公开 API、研判 SSE、WebSocket 和内部路径 404。确认 Collector 的映射刷新成功后切换外部流量，最后移除旧 Ingress 及其临时网络授权。
4. 若需要回退，先恢复前一版本入口及其网络授权，保留可用的 TLS Secret，确认前一入口能够接流后再切回并移除候选 Gateway。本次迁移无需调整业务数据。
