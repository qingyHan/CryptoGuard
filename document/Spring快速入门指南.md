# Spring 框架快速入门指南

> 本文档帮助你快速掌握 Spring 核心概念，为学习 Spring Boot 打下坚实基础。

> [Spring 官方文档 https://spring.io/projects/spring-framework](https://spring.io/projects/spring-framework)
> 
> [Spring 菜鸟教程 https://www.cainiaojc.com/spring/spring-tutorial.html](https://www.cainiaojc.com/spring/spring-tutorial.html)


---

## 目录

1. [Spring 核心概念](#一spring-核心概念)
2. [IoC 容器与依赖注入](#二ioc-容器与依赖注入)
3. [Bean 生命周期与作用域](#三bean-生命周期与作用域)
4. [AOP 面向切面编程](#四aop-面向切面编程)
5. [Spring 常用注解速查](#五spring-常用注解速查)
6. [从 Spring 过渡到 Spring Boot](#六从-spring-过渡到-spring-boot)

---

## 一、Spring 核心概念

### 1.1 什么是 Spring？

Spring 是一个**轻量级的 Java 开发框架**，核心目标是：
- **简化企业级 Java 开发**
- **解耦组件之间的依赖关系**
- **提供声明式编程能力**

### 1.2 Spring 的两大核心

| 核心 | 全称 | 作用 |
|------|------|------|
| **IoC** | Inversion of Control（控制反转） | 把对象的创建和管理交给 Spring 容器 |
| **AOP** | Aspect-Oriented Programming（面向切面编程） | 将公共逻辑（日志、事务）与业务代码分离 |

### 1.3 为什么需要 Spring？

**传统方式** - 手动管理依赖：
```java
// 问题：类之间高度耦合
public class UserService {
    private UserDao userDao = new UserDaoImpl();  // 硬编码依赖
}
```

**Spring 方式** - 依赖注入：
```java
// 优点：解耦、易测试、易替换
@Service
public class UserService {
    @Autowired
    private UserDao userDao;  // Spring 自动注入
}
```

---

## 二、IoC 容器与依赖注入

### 2.1 IoC 容器是什么？

IoC 容器就像一个**"对象工厂"**，负责：
1. **创建对象**（Bean）
2. **管理对象的生命周期**
3. **注入对象之间的依赖**

```
┌───────────────────────────────────────┐
│           IoC Container               │
│  ┌─────┐  ┌─────┐  ┌─────┐           │
│  │Bean1│  │Bean2│  │Bean3│  ...      │
│  └──┬──┘  └──┬──┘  └──┬──┘           │
│     └────────┴────────┘               │
│          依赖关系自动管理              │
└───────────────────────────────────────┘
```

### 2.2 依赖注入的三种方式

#### 方式1：构造器注入（推荐）

```java
@Service
public class OrderService {
    private final PaymentService paymentService;
    
    // 构造器注入 - 保证依赖不可变
    public OrderService(PaymentService paymentService) {
        this.paymentService = paymentService;
    }
}
```

#### 方式2：Setter 注入

```java
@Service
public class OrderService {
    private PaymentService paymentService;
    
    @Autowired
    public void setPaymentService(PaymentService paymentService) {
        this.paymentService = paymentService;
    }
}
```

#### 方式3：字段注入（简洁但不推荐用于测试）

```java
@Service
public class OrderService {
    @Autowired
    private PaymentService paymentService;
}
```

### 2.3 @Autowired vs @Resource

| 注解 | 来源 | 匹配方式 |
|------|------|----------|
| `@Autowired` | Spring | **按类型匹配**，配合 `@Qualifier` 按名称 |
| `@Resource` | JDK标准 | **按名称匹配**，找不到再按类型 |

```java
// 按类型注入
@Autowired
private UserDao userDao;

// 按名称注入（当有多个实现时）
@Autowired
@Qualifier("mysqlUserDao")
private UserDao userDao;

// 或使用 @Resource 按名称
@Resource(name = "mysqlUserDao")
private UserDao userDao;
```

---

## 三、Bean 生命周期与作用域

### 3.1 Bean 的作用域

| 作用域 | 说明 | 使用场景 |
|--------|------|----------|
| `singleton` | **单例**（默认），整个应用只有一个实例 | Service、Dao |
| `prototype` | **原型**，每次获取都创建新实例 | 有状态的 Bean |
| `request` | 每个 HTTP 请求一个实例 | Web 应用 |
| `session` | 每个 HTTP Session 一个实例 | 用户会话相关 |

```java
@Service
@Scope("singleton")  // 单例（默认可省略）
public class UserService { }

@Component
@Scope("prototype")  // 每次注入都是新实例
public class ShoppingCart { }
```

### 3.2 Bean 生命周期

```
1. 实例化 → 2. 属性注入 → 3. 初始化 → 4. 使用中 → 5. 销毁
                            ↓
                     @PostConstruct
                     init-method
                            ↓
                       Bean可用
                            ↓
                     @PreDestroy
                     destroy-method
```

```java
@Component
public class MyBean {
    
    @PostConstruct  // 初始化后执行
    public void init() {
        System.out.println("Bean 初始化完成");
    }
    
    @PreDestroy  // 销毁前执行
    public void destroy() {
        System.out.println("Bean 即将销毁");
    }
}
```

---

## 四、AOP 面向切面编程

### 4.1 AOP 核心概念

| 术语 | 英文 | 说明 |
|------|------|------|
| **切面** | Aspect | 封装横切关注点的类（如日志、事务） |
| **连接点** | JoinPoint | 程序执行的某个点（通常是方法调用） |
| **切入点** | Pointcut | 匹配连接点的表达式 |
| **通知** | Advice | 在切入点执行的增强逻辑 |

### 4.2 五种通知类型

| 通知类型 | 注解 | 执行时机 |
|----------|------|----------|
| 前置通知 | `@Before` | 方法执行前 |
| 后置通知 | `@After` | 方法执行后（无论是否异常） |
| 返回通知 | `@AfterReturning` | 方法正常返回后 |
| 异常通知 | `@AfterThrowing` | 方法抛出异常后 |
| 环绕通知 | `@Around` | 包裹整个方法执行 |

### 4.3 AOP 实战示例

```java
@Aspect
@Component
public class LoggingAspect {
    
    // 切入点：匹配 service 包下所有方法
    @Pointcut("execution(* com.example.service.*.*(..))")
    public void serviceMethods() {}
    
    // 前置通知：方法执行前记录日志
    @Before("serviceMethods()")
    public void logBefore(JoinPoint joinPoint) {
        String methodName = joinPoint.getSignature().getName();
        System.out.println("调用方法: " + methodName);
    }
    
    // 环绕通知：计算方法执行时间
    @Around("serviceMethods()")
    public Object measureTime(ProceedingJoinPoint pjp) throws Throwable {
        long start = System.currentTimeMillis();
        Object result = pjp.proceed();  // 执行目标方法
        long duration = System.currentTimeMillis() - start;
        System.out.println("执行时间: " + duration + "ms");
        return result;
    }
}
```

---

## 五、Spring 常用注解速查

### 5.1 组件声明注解

| 注解 | 说明 | 使用场景 |
|------|------|----------|
| `@Component` | 通用组件 | 工具类、配置类 |
| `@Service` | 业务层组件 | 业务逻辑处理 |
| `@Repository` | 数据访问层组件 | DAO/Mapper |
| `@Controller` | Web 控制器 | 处理 HTTP 请求 |
| `@RestController` | REST 控制器 | 等于 @Controller + @ResponseBody |

### 5.2 依赖注入注解

| 注解 | 说明 |
|------|------|
| `@Autowired` | 自动按类型注入 |
| `@Qualifier` | 指定 Bean 名称（配合 @Autowired） |
| `@Resource` | 按名称注入（JDK 标准） |
| `@Value` | 注入配置值 |

```java
@Service
public class ConfigService {
    
    @Value("${app.name}")
    private String appName;
    
    @Value("${server.port:8080}")  // 默认值 8080
    private int port;
}
```

### 5.3 配置相关注解

| 注解 | 说明 |
|------|------|
| `@Configuration` | 标记配置类 |
| `@Bean` | 声明一个 Bean |
| `@ComponentScan` | 组件扫描 |
| `@PropertySource` | 加载配置文件 |
| `@Import` | 导入其他配置类 |

```java
@Configuration
@ComponentScan("com.example")
public class AppConfig {
    
    @Bean
    public DataSource dataSource() {
        return new HikariDataSource();
    }
}
```

---

## 六、从 Spring 过渡到 Spring Boot

### 6.1 Spring Boot 做了什么？

| 特性 | Spring | Spring Boot |
|------|--------|-------------|
| 配置方式 | XML + 注解 | **约定优于配置** |
| 依赖管理 | 手动管理版本 | **Starter 自动管理** |
| 服务器 | 需要外部容器 | **内嵌 Tomcat** |
| 启动 | 复杂配置 | **一键启动** |

### 6.2 Spring Boot 核心注解

```java
@SpringBootApplication  // 等于以下三个注解的组合
// @SpringBootConfiguration - 标记配置类
// @EnableAutoConfiguration - 启用自动配置
// @ComponentScan - 组件扫描
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
```

### 6.3 你已经掌握的 Spring 知识

在学习本项目过程中，你已经接触了：

| 概念 | 项目中的应用 |
|------|-------------|
| `@Service` | BacktestService、MarketDataService |
| `@RestController` | BacktestController、AlertController |
| `@Autowired` | Service 中注入 JdbcTemplate |
| `@Configuration` | ClickHouseConfig、RedisConfig |
| `@Bean` | DataSource、JdbcTemplate 配置 |
| `@Slf4j` (Lombok) | 日志记录 |
| `@Data` (Lombok) | DTO 简化 |

---

## 七、快速实践建议

### 步骤1：创建一个简单的 Spring Boot 项目

```bash
# 使用 Spring Initializr 创建
# https://start.spring.io/
# 选择: Spring Web, Spring Data JPA, Lombok
```

### 步骤2：编写第一个 Service

```java
@Service
@Slf4j
public class HelloService {
    
    public String sayHello(String name) {
        log.info("Greeting user: {}", name);
        return "Hello, " + name + "!";
    }
}
```

### 步骤3：编写第一个 Controller

```java
@RestController
@RequestMapping("/api")
public class HelloController {
    
    @Autowired
    private HelloService helloService;
    
    @GetMapping("/hello/{name}")
    public String hello(@PathVariable String name) {
        return helloService.sayHello(name);
    }
}
```

### 步骤4：运行并测试

```bash
# 启动应用
mvn spring-boot:run

# 测试接口
curl http://localhost:8080/api/hello/世界
# 输出: Hello, 世界!
```

---

## 学习路线图

```
Spring Core (IoC + AOP)
        ↓
Spring MVC (Web开发)
        ↓
Spring Boot (快速开发)
        ↓
Spring Data (数据访问)
        ↓
Spring Cloud (微服务) [可选]
```

---

> 💡 **学习建议**：边看本项目代码边理解 Spring 概念，带着问题去学习效果更好！
