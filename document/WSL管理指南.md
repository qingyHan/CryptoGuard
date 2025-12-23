# WSL 管理指南

## 一、查看当前WSL状态

### 查看所有WSL发行版及其状态

```bash
# 查看所有发行版（详细模式）
wsl --list --verbose
# 或简写
wsl -l -v

# 查看所有发行版（简单模式）
wsl --list
# 或简写
wsl -l
```

**输出示例：**
```
NAME             STATE      VERSION
Ubuntu-24.04     Running    2
docker-desktop   Stopped    2
```

---

## 二、停止WSL发行版

### 方法1：停止特定发行版

```bash
# 停止指定的发行版
wsl --terminate <发行版名称>

# 例如，停止 Ubuntu-24.04
wsl --terminate Ubuntu-24.04

# 或使用简写
wsl -t Ubuntu-24.04
```

### 方法2：停止所有正在运行的WSL发行版

```bash
# 停止所有正在运行的发行版
wsl --shutdown
```

**注意：**
- `wsl --shutdown` 会立即终止所有正在运行的WSL发行版和WSL 2轻量级虚拟机
- 这会关闭所有WSL会话，包括所有后台进程
- 下次启动任何WSL发行版时，WSL会自动重新启动

### 方法3：从WSL内部停止（在WSL终端中执行）

```bash
# 在WSL内部执行 exit 命令
exit
```

---

## 三、设置默认WSL发行版

### 查看当前默认发行版

```bash
# 查看当前默认发行版
wsl --status
```

### 修改默认发行版

```bash
# 设置默认发行版
wsl --set-default <发行版名称>

# 例如，将 Ubuntu-24.04 设置为默认
wsl --set-default Ubuntu-24.04

# 例如，将 docker-desktop 设置为默认
wsl --set-default docker-desktop

# 或使用简写
wsl -s Ubuntu-24.04
```

### 设置默认WSL版本

```bash
# 设置新安装的发行版的默认版本（WSL 1 或 WSL 2）
wsl --set-default-version 2

# 查看当前默认版本
wsl --status
```

---

## 四、WSL版本管理

### 将发行版从WSL 1转换为WSL 2

```bash
# 1. 先停止发行版
wsl --terminate <发行版名称>

# 2. 转换为WSL 2
wsl --set-version <发行版名称> 2

# 例如
wsl --terminate Ubuntu-24.04
wsl --set-version Ubuntu-24.04 2
```

### 查看发行版的WSL版本

```bash
# 使用详细列表查看
wsl --list --verbose
```

---

## 五、常用WSL管理命令汇总

### 启动和运行

```bash
# 启动默认发行版
wsl

# 启动指定发行版
wsl -d <发行版名称>
wsl --distribution <发行版名称>

# 以指定用户身份启动
wsl -u <用户名>
wsl --user <用户名>

# 在指定发行版中执行命令（不进入交互式shell）
wsl -d <发行版名称> -- <命令>
wsl -d Ubuntu-24.04 -- ls -la
```

### 卸载发行版

```bash
# 注销（卸载）WSL发行版
wsl --unregister <发行版名称>

# 注意：此操作会永久删除发行版及其所有数据！
# 例如
wsl --unregister Ubuntu-24.04
```

### 导出和导入发行版

```bash
# 导出发行版（备份）
wsl --export <发行版名称> <导出路径.tar>

# 例如
wsl --export Ubuntu-24.04 D:\backup\ubuntu-24.04-backup.tar

# 导入发行版
wsl --import <发行版名称> <安装路径> <导出文件.tar>

# 例如
wsl --import Ubuntu-24.04 D:\WSL\Ubuntu-24.04 D:\backup\ubuntu-24.04-backup.tar
```
---

## 六、最佳实践

### 1. 定期管理WSL发行版

```bash
# 定期检查运行状态
wsl --list --verbose

# 不需要时停止发行版以释放资源
wsl --terminate <发行版名称>
```

### 2. 备份重要发行版

```bash
# 导出发行版作为备份
wsl --export Ubuntu-24.04 D:\backup\ubuntu-$(Get-Date -Format "yyyyMMdd").tar
```

### 3. 清理不用的发行版

```bash
# 查看所有发行版
wsl --list --verbose

# 卸载不需要的发行版（谨慎操作！）
wsl --unregister <发行版名称>
```

### 4. 为不同用途设置不同的默认发行版

```bash
# 开发环境使用 Ubuntu
wsl --set-default Ubuntu-24.04

# Docker相关操作时临时切换到 docker-desktop
wsl -d docker-desktop
```

---

## 七、Windows终端集成

如果您使用Windows Terminal，可以配置默认配置文件：

1. 打开 Windows Terminal 设置（`Ctrl + ,`）
2. 在"启动"部分设置"默认配置文件"
3. 选择您想要默认启动的WSL发行版

或者在设置文件中直接配置：

```json
{
  "defaultProfile": "{<Ubuntu-24.04的GUID>}",
  "profiles": {
    "defaults": {
      "startingDirectory": "\\\\wsl$\\Ubuntu-24.04\\home\\<用户名>"
    }
  }
}
```

---

## 八、快速参考命令卡片

| 操作 | 命令 |
|-----|------|
| 查看所有发行版 | `wsl --list --verbose` |
| 停止指定发行版 | `wsl --terminate <名称>` |
| 停止所有WSL | `wsl --shutdown` |
| 设置默认发行版 | `wsl --set-default <名称>` |
| 查看默认设置 | `wsl --status` |
| 启动默认发行版 | `wsl` |
| 启动指定发行版 | `wsl -d <名称>` |
| 导出发行版 | `wsl --export <名称> <路径.tar>` |
| 导入发行版 | `wsl --import <名称> <路径> <文件.tar>` |
| 卸载发行版 | `wsl --unregister <名称>` |

---

**提示：** 所有命令都可以在 PowerShell 或命令提示符（CMD）中执行。建议使用 PowerShell 以获得更好的体验。

