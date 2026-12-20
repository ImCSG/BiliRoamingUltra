# 发布流程（维护者）

本仓库为 `ImCSG/BiliRoamingUltra`，默认分支 `main`。

## 1. 准备发布

1. 更新 `gradle.properties` 的 `appVerName`（如 `Ultra1.1.0`）。
2. 更新 `CHANGELOG.md`，并新增 `docs/RELEASE_NOTES_v<version>.md`（如 `docs/RELEASE_NOTES_vUltra1.1.0.md`）。Release 的正文读取此文件。
3. 如有需要，更新 `README.md`。

## 2. 本地构建

```bash
./gradlew assembleRelease \
  -PreleaseStoreFile=/path/to/release.jks \
  -PreleaseStorePassword=****** \
  -PreleaseKeyAlias=****** \
  -PreleaseKeyPassword=******
```

产物：`app/release/BiliRoamingUltra_<version>.apk`（Xposed 模块）。

## 3. 提交并打标签

```bash
git add -A
git commit -m "发布 <version>：<简要说明>"
git tag -a v<version> -m "BiliRoamingUltra <version>"
git push ultra main
git push ultra v<version>
```

推送 `v*` 标签后，`.github/workflows/release.yml` 会自动构建 APK 并创建 GitHub Release（正文取 `docs/RELEASE_NOTES_v<version>.md`，资产为 `app/release/*.apk`）。

## 4. 仓库 Secrets（CI 签名）

在 GitHub 仓库的 Settings → Secrets and variables → Actions 中配置以下 Secrets，CI 构建的 APK 才会使用与本地一致的发布签名（未配置时会退回 debug 签名，无法覆盖安装）：

| Secret | 说明 |
| --- | --- |
| `SIGNING_KEY` | 发布 keystore 的 base64（`base64 -w0 release.jks`） |
| `KEY_STORE_PASSWORD` | keystore 密码 |
| `ALIAS` | 密钥别名 |
| `KEY_PASSWORD` | 密钥密码 |

> 注意：`.gitignore` 排除了 `*.apk`，APK 只作为 Release 附件上传，不要提交进仓库。
