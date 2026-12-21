# ClinicBook 微信小程序

患者端使用微信原生小程序，院内保留自助机。两个渠道共用后端、号源和候补顺序。门诊业务按就诊人和出诊班次防重，微信账号只标识办理人，家属代办仍须核对授权。

## 本地导入

用微信开发者工具导入本目录，项目配置为 `project.config.json`，小程序源码位于 `src/`。已配置的工作区直接使用本地 AppID。新克隆项目时，将 `project.config.example.json` 复制为 `project.config.json` 并填写自己的 AppID。开发者工具私有配置与本地 AppID 配置均由 Git 忽略。

首屏显示预约与候补规则。当前未连接微信登录或预约接口，不收集用户资料。后续如需微信登录，由服务端保管 AppSecret，不在小程序内保存。

## 检查

在仓库根目录运行 `node --test tests/wechat-config.test.cjs` 检查配置与页面文件。设置 `CLINIC_WECHAT_APPID` 时还会核对本地 AppID。静态检查不覆盖微信开发者工具编译、授权或真机调试。
