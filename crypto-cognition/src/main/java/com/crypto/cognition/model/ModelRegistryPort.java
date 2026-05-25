package com.crypto.cognition.model;

import java.util.Optional;

/**
 * 模型注册中心适配器接口 (Port)
 *
 * <p>遵循六边形架构，定义认知模块与底层模型注册表存储之间的契约，
 * 规避循环依赖，并在 crypto-api-service 侧使用 MyBatis-Plus 进行实现。</p>
 *
 * @author Qingyang Han
 * @since 3.5.0
 */
public interface ModelRegistryPort {

    /**
     * 更新指定版本的模型状态
     *
     * @param version 模型版本号
     * @param status 状态 (ACTIVE, SHADOW, RETIRED, CANDIDATE)
     */
    void updateModelStatus(String version, String status);

    /**
     * 获取指定版本的模型物理/资源路径
     *
     * @param version 模型版本号
     * @return 模型路径
     */
    Optional<String> getModelPath(String version);

    /**
     * 注册新的影子/候选模型到注册中心
     *
     * @param name 模型名称
     * @param version 模型版本号
     * @param uri 模型物理文件路径
     */
    void registerShadowModel(String name, String version, String uri);
}
