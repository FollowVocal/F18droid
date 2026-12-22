# Building F18droid

环境：Android SDK/NDK、CMake/Ninja、Go、Python 3、JDK；macOS 可选 Xcode 命令行工具（重新编译 guest 组件）。

集中配置 `app/standalone.properties`：

```
PROJECT_NAME=F18droid
APP_NAME=F18droid
APPLICATION_ID=org.f18droid.panel
APP_ICON=@mipmap/ic_launcher
VERSION_CODE=367
VERSION_NAME=0.367-research
APK_NAME=F18droid-367.apk
SIGNING_STORE=build/r61-standalone.keystore
SIGNING_ALIAS=r61-standalone
```

签名口令**不得写入仓库**。`app/standalone.properties` 只保留 keystore 路径与 alias；本地构建前通过环境变量提供：

```sh
export SIGNING_STORE_PASS=...   # 仅本地环境，不提交、不写日志
export SIGNING_KEY_PASS=...
```

历史提交中曾包含研究签名口令；在公开推送/发布前必须由项目所有者轮换凭据并审查或清理历史。不要将 `preview-test.jks`、`pass.txt`、`keystore.properties`、本地证据目录或含设备序列号的日志加入版本控制。

`APP_ICON` 是图标集中替换入口；最终图标由项目所有者设计。当前内部候选沿用既有 R61 研究密钥，本轮不生成新密钥、不更换 Preview 签名；公开或发布前是否轮换由项目所有者决定。Debug/Release 设计：当前内部调试候选保留 `--debug-mode`/debuggable；未来 Release 将使用独立正式密钥并在发布前另行配置，不在本候选内生成新密钥。

```sh
export ANDROID_HOME=... ANDROID_NDK=...
sh scripts/build.sh
sh scripts/build-fwprep.sh android
sh scripts/build-apk.sh            # 输出 build/apk/F18droid-367.apk
```

`VERSION_CODE`/`VERSION_NAME`/`APK_NAME` 可由环境变量覆盖。脚本经 `app/standalone.properties` 获取包名，可设 `IDROID_PKG` 覆盖以测试自定义 applicationId。

测试：
```sh
cd tools/fwprep && go test ./...
python3 -m unittest tests/host/test_device_profile.py tests/host/test_install_ipa_profiles.py
javac --release 8 -d build/host/java-classes app/src/dev/idroid/panel/BootGuard.java tests/host/BootGuardTest.java
java -cp build/host/java-classes dev.idroid.panel.BootGuardTest build/host/fwprep
```
