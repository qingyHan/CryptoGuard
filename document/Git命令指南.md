# Git 版本控制命令指南

## 一、基础概念

```
工作区 (Working Directory)  →  git add  →  暂存区 (Stage)  →  git commit  →  本地仓库 (Repository)
```

## 二、日常操作

### 2.1 查看状态
```bash
git status                    # 查看当前状态
git log --oneline            # 查看简洁提交历史
git log --oneline -5         # 只看最近5条
git diff                      # 查看未暂存的改动
git diff --staged            # 查看已暂存但未提交的改动
```

### 2.2 提交代码
```bash
git add .                     # 暂存所有改动
git add <文件名>              # 暂存指定文件
git commit -m "提交说明"      # 提交到本地仓库
git commit -am "说明"         # 跳过暂存直接提交（仅对已跟踪文件有效）
```

---

## 三、版本回退（重点）

### 3.1 回退场景对照表

| 场景 | 命令 | 效果 |
|-----|------|------|
| 撤销工作区改动 | `git checkout -- <文件>` | 文件回到最后一次commit状态 |
| 撤销所有工作区改动 | `git checkout -- .` | 所有文件回到最后一次commit |
| 取消暂存 | `git reset HEAD <文件>` | 从暂存区移除，保留工作区改动 |
| 回退到上一个提交 | `git reset --soft HEAD~1` | 保留代码改动，仅撤销commit |
| 回退并丢弃改动 | `git reset --hard HEAD~1` | **危险**：完全回退，丢弃所有改动 |
| 回退到指定版本 | `git reset --hard <commit-id>` | 回退到指定提交 |

### 3.2 三种 reset 模式详解

```bash
# --soft：撤销commit，保留暂存区和工作区
git reset --soft HEAD~1

# --mixed（默认）：撤销commit和暂存，保留工作区
git reset HEAD~1

# --hard：完全回退，丢弃所有改动（慎用！）
git reset --hard HEAD~1
```

### 3.3 实战示例

```bash
# 场景1：代码改错了，想恢复到上次提交
git checkout -- .

# 场景2：刚提交完发现有问题，想撤销这次提交重新改
git reset --soft HEAD~1    # 代码还在，可以继续修改

# 场景3：回退到某个特定版本
git log --oneline          # 先查看提交ID
git reset --hard 7d556cb   # 回退到该版本

# 场景4：误删文件，想恢复
git checkout HEAD -- <文件名>
```

---

## 四、分支管理

### 4.1 基础操作
```bash
git branch                   # 查看所有分支
git branch <分支名>          # 创建分支
git checkout <分支名>        # 切换分支
git checkout -b <分支名>     # 创建并切换（常用）
git merge <分支名>           # 合并指定分支到当前分支
git branch -d <分支名>       # 删除分支
```

### 4.2 推荐工作流
```bash
# 1. 开发新功能前，创建分支
git checkout -b feature-xxx

# 2. 开发完成后提交
git add .
git commit -m "feat: add xxx feature"

# 3. 切回主分支合并
git checkout master
git merge feature-xxx

# 4. 删除功能分支
git branch -d feature-xxx
```

---

## 五、远程仓库（可选）

```bash
git remote add origin <仓库地址>    # 添加远程仓库
git push -u origin master           # 首次推送
git push                            # 后续推送
git pull                            # 拉取更新
git clone <仓库地址>                # 克隆仓库
```

---

## 六、常用Commit规范

| 前缀 | 用途 | 示例 |
|-----|------|------|
| `feat:` | 新功能 | `feat: add user login` |
| `fix:` | 修复Bug | `fix: resolve null pointer` |
| `docs:` | 文档更新 | `docs: update README` |
| `refactor:` | 重构代码 | `refactor: extract helper method` |
| `style:` | 代码格式 | `style: format code` |
| `test:` | 测试相关 | `test: add unit tests` |

---

## 七、紧急救援

### 7.1 误操作 reset --hard 后恢复
```bash
git reflog                   # 查看所有操作记录
git reset --hard <reflog中的commit-id>
```

### 7.2 放弃本地所有修改，强制同步远程
```bash
git fetch origin
git reset --hard origin/master
```

---

## 八、当前项目提交记录

```
4b3f6ca fix: add class-level SuppressWarnings to eliminate null safety warnings
555da8a fix: resolve null safety warnings with NonNull annotations
7d556cb Initial commit: Crypto trading real-time alert system
```

**回退到初始版本**：`git reset --hard 7d556cb`

---

*更新时间: 2025-12-23*
