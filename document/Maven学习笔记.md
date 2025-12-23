# Maven 学习笔记

> 本文档从基础概念到实战应用，系统讲解 Maven 的核心知识点。

---

## 一、Maven 简介

### 1.1 什么是 Maven？

Maven 是一个项目管理和构建工具，主要用于：
- **依赖管理**：自动下载和管理项目依赖
- **项目构建**：编译、测试、打包、部署一键完成
- **项目规范**：统一目录结构和构建流程

### 1.2 核心优势

| 优势 | 说明 |
|------|------|
| **约定优于配置** | 标准目录结构，开箱即用 |
| **依赖自动管理** | 自动下载并解决依赖冲突 |
| **插件生态丰富** | 编译、测试、打包等一应俱全 |
| **多模块支持** | 轻松管理大型项目 |

---

## 二、核心概念

### 2.1 Maven 坐标（GAV）

唯一标识一个项目或依赖：

```xml
<groupId>com.crypto</groupId>           <!-- 组织ID -->
<artifactId>crypto-common</artifactId>  <!-- 项目ID -->
<version>1.0.0</version>                <!-- 版本号 -->
```

**示例**：
- `org.springframework.boot:spring-boot-starter-web:3.2.0`
- `com.mysql:mysql-connector-j:8.0.33`

### 2.2 Maven 生命周期

```
clean 生命周期:
  clean → 清理 target 目录

default 生命周期:
  validate → compile → test → package → install → deploy
  
  compile:  编译源代码
  test:     运行单元测试
  package:  打包成 jar/war
  install:  安装到本地仓库
  deploy:   部署到远程仓库

site 生命周期:
  site → 生成项目文档
```

**执行特点**：执行某个阶段时，会先执行前面的所有阶段。

### 2.3 Maven 仓库

```
中央仓库 (Maven Central)
    ↓
镜像仓库 (阿里云等)
    ↓
本地仓库 (~/.m2/repository)
    ↓
项目依赖
```

**依赖下载顺序**：本地仓库 → 镜像仓库 → 中央仓库

### 2.4 打包类型

| packaging | 产出 | 用途 |
|-----------|------|------|
| `pom` | 无 | 父工程，用于聚合多个子模块 |
| `jar` | .jar | 普通 Java 应用、库 |
| `war` | .war | Web 应用 |

---

## 三、常用命令

### 3.1 基础构建命令

| 命令 | 说明 | 常用参数 |
|------|------|---------|
| `mvn clean` | 清理 target 目录 | - |
| `mvn compile` | 编译源代码 | - |
| `mvn test` | 运行单元测试 | `-DskipTests` 跳过测试 |
| `mvn package` | 打包成 jar/war | `-DskipTests` |
| `mvn install` | 安装到本地仓库 | `-DskipTests` |
| `mvn deploy` | 部署到远程仓库 | - |

**常用组合**：
```bash
# 清理并打包（最常用）
mvn clean package -DskipTests

# 安装到本地仓库
mvn clean install -DskipTests

# 强制更新依赖
mvn clean install -U -DskipTests
```

### 3.2 依赖管理命令

| 命令 | 说明 |
|------|------|
| `mvn dependency:tree` | 查看依赖树 |
| `mvn dependency:analyze` | 分析未使用/缺失的依赖 |
| `mvn dependency:resolve` | 下载所有依赖 |
| `mvn dependency:copy-dependencies` | 复制依赖到指定目录 |

**示例**：
```bash
# 查看依赖树并输出到文件
mvn dependency:tree > deps.txt

# 分析依赖问题
mvn dependency:analyze

# 复制依赖到 libs 目录
mvn dependency:copy-dependencies -DoutputDirectory=libs
```

### 3.3 多模块项目命令

| 参数 | 说明 | 示例 |
|------|------|------|
| `-pl <module>` | 指定构建的模块 | `mvn install -pl crypto-api` |
| `-am` | 同时构建依赖模块 | `mvn install -pl crypto-api -am` |
| `-rf <module>` | 从指定模块继续构建 | `mvn install -rf :crypto-api` |
| `-N` | 不递归到子模块 | `mvn install -N` |

**示例**：
```bash
# 只构建 crypto-flink-jobs 及其依赖
mvn clean install -pl crypto-flink-jobs -am -DskipTests

# 从 crypto-api-service 继续构建
mvn clean install -rf :crypto-api-service -DskipTests
```

### 3.4 性能优化命令

| 参数 | 说明 | 示例 |
|------|------|------|
| `-T <n>` | 多线程并行构建 | `mvn install -T 4` |
| `-T 1C` | 每个CPU核心1个线程 | `mvn install -T 1C` |
| `-o` | 离线模式 | `mvn package -o` |

**示例**：
```bash
# 4 线程并行构建
mvn clean install -T 4 -DskipTests

# 自动分配线程数
mvn clean install -T 1C -DskipTests
```

### 3.5 调试诊断命令

| 参数 | 说明 |
|------|------|
| `-X` | DEBUG 模式（详细日志） |
| `-e` | 显示完整错误堆栈 |
| `-v` | 显示 Maven 版本 |
| `-q` | 安静模式（减少日志） |

**示例**：
```bash
# 查看详细构建日志
mvn clean install -X -e

# 查看 Maven 版本信息
mvn -v
```

### 3.6 Spring Boot 专用

| 命令 | 说明 |
|------|------|
| `mvn spring-boot:run` | 快速运行应用 |
| `mvn spring-boot:build-image` | 构建 Docker 镜像 |

**示例**：
```bash
# 运行应用并指定 profile
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

### 3.7 帮助命令

| 命令 | 说明 |
|------|------|
| `mvn help:effective-pom` | 查看最终生效的 POM |
| `mvn help:describe -Dplugin=<插件名>` | 查看插件详情 |

**示例**：
```bash
# 查看有效 POM（包含继承和合并后的配置）
mvn help:effective-pom > effective-pom.xml

# 查看编译插件详情
mvn help:describe -Dplugin=compiler -Ddetail
```

---

## 四、POM 配置详解

### 4.1 基本结构

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project>
    <modelVersion>4.0.0</modelVersion>
    
    <!-- 项目坐标 -->
    <groupId>com.crypto</groupId>
    <artifactId>crypto-platform</artifactId>
    <version>1.0.0</version>
    <packaging>pom</packaging>
    
    <!-- 项目信息 -->
    <name>项目名称</name>
    <description>项目描述</description>
    
    <!-- 属性配置 -->
    <properties>...</properties>
    
    <!-- 依赖管理 -->
    <dependencyManagement>...</dependencyManagement>
    
    <!-- 实际依赖 -->
    <dependencies>...</dependencies>
    
    <!-- 构建配置 -->
    <build>...</build>
</project>
```

### 4.2 父子模块配置

**父工程（packaging=pom）**：
```xml
<packaging>pom</packaging>

<!-- 聚合子模块 -->
<modules>
    <module>crypto-common</module>
    <module>crypto-api-service</module>
    <module>crypto-flink-jobs</module>
</modules>

<!-- 统一管理依赖版本 -->
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.projectlombok</groupId>
            <artifactId>lombok</artifactId>
            <version>1.18.36</version>
        </dependency>
    </dependencies>
</dependencyManagement>
```

**子模块**：
```xml
<!-- 继承父工程 -->
<parent>
    <groupId>com.crypto</groupId>
    <artifactId>crypto-platform</artifactId>
    <version>1.0.0</version>
</parent>

<artifactId>crypto-common</artifactId>
<packaging>jar</packaging>

<!-- 使用父工程定义的依赖（不需要写 version）-->
<dependencies>
    <dependency>
        <groupId>org.projectlombok</groupId>
        <artifactId>lombok</artifactId>
    </dependency>
</dependencies>
```

### 4.3 属性配置

```xml
<properties>
    <!-- 编码和 JDK 版本 -->
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <java.version>21</java.version>
    <maven.compiler.source>21</maven.compiler.source>
    <maven.compiler.target>21</maven.compiler.target>
    
    <!-- 依赖版本统一管理 -->
    <spring-boot.version>3.5.8</spring-boot.version>
    <flink.version>1.19.1</flink.version>
    <lombok.version>1.18.36</lombok.version>
</properties>

<!-- 使用属性 -->
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-web</artifactId>
    <version>${spring-boot.version}</version>
</dependency>
```

### 4.4 依赖管理

#### dependencyManagement vs dependencies

| 标签 | 作用 | 是否实际引入 | 使用位置 |
|------|------|------------|---------|
| `dependencyManagement` | 声明版本 | ❌ 否 | 父 POM |
| `dependencies` | 实际引入 | ✅ 是 | 子模块 |

**父 POM**：
```xml
<dependencyManagement>
    <dependencies>
        <!-- 只声明版本，不实际引入 -->
        <dependency>
            <groupId>com.google.guava</groupId>
            <artifactId>guava</artifactId>
            <version>33.3.1-jre</version>
        </dependency>
        
        <!-- 导入 BOM -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-dependencies</artifactId>
            <version>${spring-boot.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

**子模块**：
```xml
<dependencies>
    <!-- 自动继承父 POM 的版本 -->
    <dependency>
        <groupId>com.google.guava</groupId>
        <artifactId>guava</artifactId>
    </dependency>
</dependencies>
```

### 4.5 依赖作用域

```xml
<dependency>
    <groupId>org.projectlombok</groupId>
    <artifactId>lombok</artifactId>
    <scope>provided</scope>  <!-- 编译时需要，运行时不打包 -->
</dependency>

<dependency>
    <groupId>org.junit.jupiter</groupId>
    <artifactId>junit-jupiter</artifactId>
    <scope>test</scope>  <!-- 仅测试时可用 -->
</dependency>
```

| scope | 编译 | 测试 | 运行 | 打包 | 典型场景 |
|-------|------|------|------|------|---------|
| `compile`（默认） | ✅ | ✅ | ✅ | ✅ | Spring、Guava |
| `provided` | ✅ | ✅ | ❌ | ❌ | Lombok、Servlet API |
| `runtime` | ❌ | ✅ | ✅ | ✅ | MySQL Driver |
| `test` | ❌ | ✅ | ❌ | ❌ | JUnit、Mockito |
| `import` | - | - | - | - | BOM 导入 |

### 4.6 排除依赖

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-web</artifactId>
    <exclusions>
        <!-- 排除默认的 Tomcat -->
        <exclusion>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-tomcat</artifactId>
        </exclusion>
    </exclusions>
</dependency>

<!-- 添加 Undertow -->
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-undertow</artifactId>
</dependency>
```

### 4.7 插件配置

**Maven 编译插件**：
```xml
<build>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-compiler-plugin</artifactId>
            <version>3.13.0</version>
            <configuration>
                <source>21</source>
                <target>21</target>
                <encoding>UTF-8</encoding>
            </configuration>
        </plugin>
    </plugins>
</build>
```

**Spring Boot 打包插件**：
```xml
<plugin>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-maven-plugin</artifactId>
    <version>${spring-boot.version}</version>
    <executions>
        <execution>
            <goals>
                <goal>repackage</goal>
            </goals>
        </execution>
    </executions>
</plugin>
```

**Maven Shade 插件（打 Uber JAR）**：
```xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-shade-plugin</artifactId>
    <version>3.6.0</version>
    <executions>
        <execution>
            <phase>package</phase>
            <goals>
                <goal>shade</goal>
            </goals>
            <configuration>
                <transformers>
                    <transformer implementation="org.apache.maven.plugins.shade.resource.ManifestResourceTransformer">
                        <mainClass>com.crypto.Main</mainClass>
                    </transformer>
                </transformers>
            </configuration>
        </execution>
    </executions>
</plugin>
```

### 4.8 仓库配置

```xml
<repositories>
    <!-- 阿里云镜像（加速） -->
    <repository>
        <id>aliyun</id>
        <url>https://maven.aliyun.com/repository/public</url>
        <releases>
            <enabled>true</enabled>
        </releases>
        <snapshots>
            <enabled>false</enabled>
        </snapshots>
    </repository>
</repositories>
```

### 4.9 Profile 配置

```xml
<profiles>
    <!-- 开发环境 -->
    <profile>
        <id>dev</id>
        <activation>
            <activeByDefault>true</activeByDefault>
        </activation>
        <properties>
            <env>dev</env>
        </properties>
    </profile>
    
    <!-- 生产环境 -->
    <profile>
        <id>prod</id>
        <properties>
            <env>prod</env>
        </properties>
    </profile>
</profiles>
```

**使用**：
```bash
mvn package -Pprod
```

---

## 五、目录结构

```
项目根目录/
├── pom.xml                    # 项目配置文件
├── src/
│   ├── main/
│   │   ├── java/             # 源代码
│   │   ├── resources/        # 配置文件
│   │   └── webapp/           # Web 资源（war 项目）
│   └── test/
│       ├── java/             # 测试代码
│       └── resources/        # 测试配置
└── target/                   # 编译输出（mvn clean 删除）
    ├── classes/              # 编译后的 .class 文件
    ├── test-classes/         # 测试 .class 文件
    └── *.jar                 # 打包产物
```

---

## 六、实战技巧

### 6.1 快速构建

```bash
# 标准构建流程
mvn clean package -DskipTests

# 多线程加速（4线程）
mvn clean package -T 4 -DskipTests

# 强制更新依赖
mvn clean install -U -DskipTests
```

### 6.2 依赖问题排查

```bash
# 查看完整依赖树
mvn dependency:tree > deps.txt

# 查看依赖冲突
mvn dependency:tree -Dverbose

# 分析未使用的依赖
mvn dependency:analyze

# 清理并重新下载
mvn dependency:purge-local-repository
mvn clean install -U
```

### 6.3 本地开发

```bash
# 快速运行 Spring Boot 应用
cd crypto-api-service
mvn spring-boot:run

# 指定配置文件
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

### 6.4 版本管理

```bash
# 检查依赖更新
mvn versions:display-dependency-updates

# 批量修改版本号
mvn versions:set -DnewVersion=2.0.0
mvn versions:commit  # 确认
mvn versions:revert  # 回滚
```

### 6.5 常见问题解决

**问题1：依赖下载失败**
```bash
# 删除缓存并重新下载
rm -rf ~/.m2/repository/org/springframework
mvn clean install -U
```

**问题2：内存不足**
```bash
# Windows
set MAVEN_OPTS=-Xmx2048m -XX:MaxMetaspaceSize=512m

# Linux/Mac
export MAVEN_OPTS="-Xmx2048m -XX:MaxMetaspaceSize=512m"
```

**问题3：查看有效配置**
```bash
# 查看最终生效的 POM
mvn help:effective-pom > effective-pom.xml
```

---

## 七、本项目应用

### 7.1 项目结构

```
crypto-analysis-platform (父工程, packaging=pom)
├── pom.xml
├── crypto-common (子模块, jar)
├── crypto-collector (子模块, jar)
├── crypto-flink-jobs (子模块, jar)
└── crypto-api-service (子模块, jar)
```

### 7.2 常用命令

```bash
# 完整构建所有模块
mvn clean install -DskipTests

# 只构建 Flink 作业
mvn clean package -pl crypto-flink-jobs -am -DskipTests

# 只构建 API 服务
mvn clean package -pl crypto-api-service -am -DskipTests

# 查看依赖树
mvn dependency:tree -pl crypto-flink-jobs

# 本地运行服务
cd crypto-api-service && mvn spring-boot:run
cd crypto-collector && mvn spring-boot:run
```

### 7.3 构建流程

```bash
# 1. 清理旧文件
mvn clean

# 2. 编译所有模块
mvn compile

# 3. 打包（生成 jar）
mvn package -DskipTests

# 4. 产物位置
crypto-common/target/crypto-common-1.0.0.jar
crypto-collector/target/crypto-collector-1.0.0.jar
crypto-flink-jobs/target/crypto-flink-jobs-1.0.0.jar
crypto-api-service/target/crypto-api-service-1.0.0.jar
```

---

## 八、快速参考

### 8.1 常用命令速查

| 任务 | 命令 |
|------|------|
| 清理构建 | `mvn clean` |
| 编译代码 | `mvn compile` |
| 运行测试 | `mvn test` |
| 打包项目 | `mvn package -DskipTests` |
| 安装到本地 | `mvn install -DskipTests` |
| 多线程构建 | `mvn clean install -T 4 -DskipTests` |
| 查看依赖树 | `mvn dependency:tree` |
| 分析依赖 | `mvn dependency:analyze` |
| 强制更新 | `mvn clean install -U` |
| 查看有效POM | `mvn help:effective-pom` |
| 运行应用 | `mvn spring-boot:run` |
| DEBUG模式 | `mvn package -X -e` |

### 8.2 常用参数

| 参数 | 说明 |
|------|------|
| `-DskipTests` | 跳过测试执行 |
| `-Dmaven.test.skip=true` | 跳过测试编译和执行 |
| `-U` | 强制更新 SNAPSHOT 依赖 |
| `-T 4` | 4 线程并行构建 |
| `-pl <module>` | 指定构建模块 |
| `-am` | 同时构建依赖模块 |
| `-rf <module>` | 从指定模块继续 |
| `-X` | DEBUG 模式 |
| `-e` | 显示错误堆栈 |
| `-o` | 离线模式 |
| `-q` | 安静模式 |
| `-N` | 不递归子模块 |

### 8.3 POM 关键标签

| 标签 | 说明 |
|------|------|
| `<groupId>` | 组织 ID |
| `<artifactId>` | 项目 ID |
| `<version>` | 版本号 |
| `<packaging>` | 打包类型（pom/jar/war）|
| `<properties>` | 属性配置 |
| `<dependencyManagement>` | 依赖版本管理（父POM）|
| `<dependencies>` | 实际依赖 |
| `<build>` | 构建配置 |
| `<plugins>` | 插件配置 |

---

**文档版本**：2.0  
**最后更新**：2025-12-11
