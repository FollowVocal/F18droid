# R117.1.4 Ed25519 Experiment Authorization Schema

位置（Guest 内）：`files/ios18/experiment-auth.json`
撤销列表：`files/ios18/experiment-auth-revoked.json`
状态：`files/ios18/experiment-state.json`

Token 外层为严格两字段信封：`{"payload":{...},"signature":"<base64 88 chars>"}`。
Ed25519 签名对象是 canonical payload 的 ASCII/UTF-8 字节，不包含 `signature`，
也不对任意序列化后的 envelope 直接签名。

## canonical payload 字段顺序（紧凑、无空白）

```
{"version":1,"purpose":"22G100_H4_MINIMAL_BRINGUP","machine":"iPhone14,7",
 "os_build":"22G100","darwin":"24.6.0","kernel_build_sha256":"<64 lowercase hex>",
 "experiment_generation":<uint>=1,"serial":<uint>=1,"nonce":"<8..128 safe chars>",
 "issued_at":"YYYY-MM-DDTHH:MM:SSZ","not_before":"YYYY-MM-DDTHH:MM:SSZ",
 "expires_at":"YYYY-MM-DDTHH:MM:SSZ",
 "permissions":["H4_BRINGUP","HCI_RESET_ONLY","RECORD_LOGS"]}
```

（上述换行仅为排版；实际 canonical 字节不含换行与空格。权限输入顺序可变但
解析后固定为最小三项集合；重复、缺失或越界权限均拒绝。）

## 严格解析规则

- JSON 必须为 ASCII，拒绝重复 key、未知字段、类型错误、非整数数字。
- `version = 1`；`purpose = 22G100_H4_MINIMAL_BRINGUP`。
- `machine/os_build/darwin` 固定为 `iPhone14,7` / `22G100` / `24.6.0`。
- `kernel_build_sha256` 必须为 64 位小写 hex。
- `experiment_generation` 与 `serial` 必须 >= 1。
- 时间必须严格 `YYYY-MM-DDTHH:MM:SSZ`，且 `issued_at <= not_before < expires_at`。
- `signature` 必须为规范 Base64 编码的 64 字节（88 字符，`==` 结尾）。
- 重复 nonce、serial 撤销、`all=true` 撤销、任何损坏均 Fail Closed。
- 本项目所有者公钥在 R117.1.4 仍未配置（`owner_key.hpp: kConfigured=false`），
  因此运行时即使存在格式正确的 Token 也返回 `owner_key_unconfigured` 并保持关闭。
- `experimental/tests/fixtures/` 内 Token 仅由临时测试种子生成，不是所有者密钥，
  也不是可用于真实实验的授权 Token。