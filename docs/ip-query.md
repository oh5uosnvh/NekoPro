# 信息查询：数据与验收边界

- **出口**：`GET https://ipx.al/json` 是请求实际经过的出口。连接时请求通过当前 mixed 入站（仍受用户路由规则影响），不在失败后偷偷直连；未连接时标为当前网络出口。
- **目标地址**：ipx.al 自己的报告页面链接 `/<IP>/json`。在 2026-12-08 实测，`/json?ip=1.1.1.1` 和 `/json?ip=8.8.8.8` 返回的是请求者出口，不能用作入口归属；两个对应的路径段 URL 各自返回了预期地址。客户端再次按 IP 字节语义核对回显，地址不匹配即丢弃。注册国不是使用国；黑名单取 `dnsbl.supported` 和 `dnsbl.list[].status`，不从综合健康分推断。没有充分数据时显示未知。
- **入口**：连接状态下从 `currentProfile` 指向的活动节点读取唯一的原始 `server`（含 Hosts 映射前的原域名及 raw outbound）。无连接、无单一 server 的整份配置或链不猜入口。本地模式中域名使用设备可用的本地 DNS（可用时走底层网络），展示本次拿到的所有可用地址；不是跨运营商实测，也不证明节点本次拨号命中了列表中某个 IP。私网地址不发送到外部归属服务。手动搜索是另一张卡，不改变入口或出口。
- **三网模式**：用户主动切换后，域名可经 [BOCE 官方 DNS API](https://www.boce.com/document/api/140/133) 创建 A 记录任务，使用账户波点，按移动、联通、电信各一个节点分别展示。API Key 仅存进程内，节点所属运营商来自节点列表，解析地址来自对应任务的 records（不是测点自身 IP）。缺授权、超时或缺线路都不回退为本机结果。AntPing、TCPing 仅提供网页入口，无三站自动轮换。
- **解锁**：按 Bettbox 的 `media_unlock_checker.dart` / model / page 思路做 Kotlin 平台探测。本次覆盖 9 个 AI 与 12 个流媒体平台（含 YouTube Music、iQIYI、Crunchyroll 及 4 个香港电视服务）。区域、页面标记或边缘网络可达性不等于真实账号可以对话、订阅或播放；检测完成后完整可用为绿，其他为红并显示不可用、仅部分可用或本次检测失败；后者不等于永久封锁。没有移植 Bettbox 全平台、全部回退/批量策略、登录态或逐平台播放实测。
- **图标**：常用品牌轮廓源自 [Simple Icons v13.21.0](https://github.com/simple-icons/simple-icons/tree/13.21.0)，CC0-1.0；Grok 使用 X 标识、Disney+ 使用本地简化字标。颜色不随探测成功与否去饱和。

离线 JUnit：`AddressReportTest`、`QueryTasksTest`、`ServiceProbeTest`。Android 门禁：`IpQuerySheetInstrumentedTest` 使用假网络改变页签、整页重测、输入不同域名并校验三种地址不混用，不代替真机真实代理联网验收。

补充 11 项服务图标取自 GPL-3.0 的 [Bettbox assets/svg](https://github.com/appshubcc/Bettbox/tree/main/assets/svg)，转换为 Android vector，单色标采用固定强调色。
