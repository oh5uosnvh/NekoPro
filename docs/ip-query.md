# 信息查询：数据与验收边界

- **出口**：`GET https://ipx.al/json` 是请求实际经过的出口。连接时请求通过当前 mixed 入站（仍受用户路由规则影响），不在失败后偷偷直连；未连接时标为当前网络出口。
- **目标地址**：ipx.al 自己的报告页面链接 `/<IP>/json`。在 2026-12-08 实测，`/json?ip=1.1.1.1` 和 `/json?ip=8.8.8.8` 返回的是请求者出口，不能用作入口归属；两个对应的路径段 URL 各自返回了预期地址。客户端再次按 IP 字节语义核对回显，地址不匹配即丢弃。注册国不是使用国；黑名单取 `dnsbl.supported` 和 `dnsbl.list[].status`，不从综合健康分推断。没有充分数据时显示未知。
- **入口**：连接状态下从 `currentProfile` 指向的活动节点读取当前显示的 `server`（Hosts 改写后取目标地址，raw outbound 取唯一入口）。无连接、无单一 server 的整份配置或链不猜入口。域名同时使用设备可用的本地 DNS（可用时走底层网络），展示本次拿到的所有可用地址；不是跨运营商实测，也不证明节点本次拨号命中了列表中某个 IP。私网地址不发送到外部归属服务。手动搜索是另一张卡，不改变入口或出口。
- **域名解析**：本机 DNS 加广东、上海、北京各自的移动、联通、电信九种 ECS 模拟视角。查询公共域名时通过当前网络路径将域名和固定代表网段发给阿里公共 DNS，分别取 A 和 AAAA。相同地址只展示一次；界面只显示域名、地址及归属。ECS 模拟反映 DNS 调度，线路可达性需另测。单标签和本地保留域名仅走本机，IP 输入直接查归属。
- **解锁**：按 Bettbox 的 `media_unlock_checker.dart` / model / page 思路做 Kotlin 平台探测。本次覆盖 Bettbox 默认显示的 9 个 AI 与 8 个流媒体平台（Netflix、Disney+、YouTube、YouTube Music、Spotify、TikTok、iQIYI、Crunchyroll）。区域、页面标记或边缘网络可达性不等于真实账号可以对话、订阅或播放；检测完成后完整可用为绿，其他为红并显示不可用、仅部分可用或本次检测失败；后者不等于永久封锁。没有移植 Bettbox 全平台、全部回退/批量策略、登录态或逐平台播放实测。
- **图标**：常用品牌轮廓源自 [Simple Icons v13.21.0](https://github.com/simple-icons/simple-icons/tree/13.21.0)，CC0-1.0；Grok 使用 X 标识、Disney+ 使用本地简化字标。颜色不随探测成功与否去饱和。

离线 JUnit：`AddressReportTest`、`QueryTasksTest`、`ServiceProbeTest`。Android 门禁：`IpQuerySheetInstrumentedTest` 使用假网络改变页签、整页重测、输入不同域名并校验三种地址不混用，不代替真机真实代理联网验收。

补充的服务图标取自 GPL-3.0 的 [Bettbox assets/svg](https://github.com/appshubcc/Bettbox/tree/main/assets/svg)，转换为 Android vector，单色标采用固定强调色。
