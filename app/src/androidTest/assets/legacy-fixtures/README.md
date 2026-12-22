# 旧版账本迁移样本

样本由 `LegacyStoreMigrationSampleTest.exportActualFormatSixDatabaseWithCompleteHistory` 在独立 Android 16 测试模拟器上调用 0.7.0 的 Room `LedgerStore` 实际创建。测试验证格式 6 备份回放、数据库关闭后重新打开、复制后的数据库重新打开，以及每种方式产生的账本状态和完整修改历史。

两个文件来自同一次测试执行，包含 9 个修改版本、联合购买、解散后的付款凭证、普通及终身付款退款、未知金额、仅到期日、折算升级、分类、照片图标、自定义字段以及撤销和恢复。自定义字段中包含测试用的公开示例值，用于验证疑似凭据确认流程。

| 文件 | SHA-256 |
|---|---|
| `ledger-format-6.json` | `79a2a6ffae9e4fd0b344ba83b2d155a12e4167aea173cf967c7a12ff72a32e12` |
| `ledger-room-v2.db` | `db32da6a9c32ff1e94fba41585a32bd24defebab4467915141884b0db9331adc` |
