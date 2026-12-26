# 统一加壳流水线（shared-packer）
混淆→加壳→签名→哈希入更新清单→验证两遍。以后所有软件发布前必走。
- 安卓: R8全量混淆(mapping归档不外发) + StrEnc字符串加密 + crabshell加壳(试点真机通过后启用) + apksigner签名哈希校验
  `python3 packer.py android <app.apk> --mapping mapping.txt --out manifest.json`
- Windows/Go: garble -literals -tiny 混淆 + 启动自校验 + cosign签名(可用时)，不用UPX
  `python3 packer.py windows <go项目目录> --out app.exe --manifest manifest.json`
- 验证两遍: `python3 packer.py verify manifest.json --file <文件>`
- 字符串加密: `python3 packer.py strenc "明文"`，App内用 StrEnc.d(密文)
说明: 加固只提高逆向成本；令牌/卡密秘密仍留服务器。crabshell需Rust+apktool，真机试点通过前不进正式包。
Rust工具链已装隔离目录 `~/workspace/toolchains/rust/`（rustc/cargo 1.101.0，2026-12-25），packer自动识别。crabshell源码构建触发执行风险检查，待老板确认后试点加壳。
- 2026-12-25 修壳：crabshell 加载器落 dex 改为临时文件+unlink旧只读dex+原子rename，写失败不加载旧dex；旧壳禁止再发，Muse中心再加壳必须用修好加载器。卡密管理 v1.2.7/2112 已用修好加载器发布，双清单2112一致，未真机验证。
- 测试验证包例外（2026-12-25 老板定）：给潘凤/马超验证的软件发不加壳版；有卡密生成专用测试卡（kind=test，不绑设备，服务器 generate_test 带 tester），正式版仍加壳+正常卡密。测试卡不对外发。
